package com.Brafurries.API.auth.common;

import com.Brafurries.API.auth.common.dto.AuthDtos.LoginResponse;
import com.Brafurries.API.auth.common.dto.SessionHandoffDtos.ExchangeRequest;
import com.Brafurries.API.auth.common.dto.SessionHandoffDtos.IssueRequest;
import com.Brafurries.API.auth.common.dto.SessionHandoffDtos.IssueResponse;
import com.Brafurries.API.auth.social.SocialFrontendOriginPolicy;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.repository.user.UserRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Hands an existing BraFurries session to another first-party origin (the Coddy
 * and Creators sites) without a new login. The signed-in origin asks for a one-time code bound
 * to the target origin and to a PKCE S256 challenge created by the target; the
 * target exchanges code + verifier for an independent session of its own.
 *
 * Only SHA-256(code) is stored. Codes live {@value #TTL_SECONDS}s, are consumed
 * on the first exchange attempt (even a failed one) and die if the account's
 * auth_version changes. All times are computed by the database in UTC.
 */
@Service
public class SessionHandoffService {

    static final int TTL_SECONDS = 60;
    static final int MAX_CODES_PER_MINUTE = 10;
    static final String INVALID = "Código de sessão inválido ou expirado";

    private static final Pattern CHALLENGE = Pattern.compile("^[A-Za-z0-9_-]{43}$");
    private static final Pattern VERIFIER = Pattern.compile("^[A-Za-z0-9._~-]{43,128}$");
    private static final Pattern CODE = Pattern.compile("^[A-Za-z0-9_-]{43}$");

    private final JdbcTemplate jdbc;
    private final UserRepository users;
    private final AuthService authService;
    private final TokenService tokenService;
    private final SocialFrontendOriginPolicy originPolicy;

    public SessionHandoffService(
        JdbcTemplate jdbc,
        UserRepository users,
        AuthService authService,
        TokenService tokenService,
        SocialFrontendOriginPolicy originPolicy
    ) {
        this.jdbc = jdbc;
        this.users = users;
        this.authService = authService;
        this.tokenService = tokenService;
        this.originPolicy = originPolicy;
    }

    @Transactional
    public IssueResponse issue(Authentication auth, IssueRequest request) {
        if (!"S256".equals(request.codeChallengeMethod())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Método de verificação não suportado");
        }
        if (!originPolicy.isSessionHandoffTarget(request.targetOrigin())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Destino não permitido");
        }
        if (request.codeChallenge() == null || !CHALLENGE.matcher(request.codeChallenge()).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Desafio de verificação inválido");
        }
        // Locks the account and re-checks that the caller's token is still the
        // current auth_version (AccountActor.matches).
        User user = AccountActor.findLocked(users, auth)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Usuário não autenticado"));
        authService.requireSessionEligible(user);

        Integer recent = jdbc.queryForObject("""
                SELECT COUNT(*) FROM user_session_handoff_codes
                WHERE user_id = ? AND created_at > UTC_TIMESTAMP(6) - INTERVAL 60 SECOND
                """, Integer.class, user.getId());
        if (recent != null && recent >= MAX_CODES_PER_MINUTE) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Muitas tentativas. Aguarde um minuto.");
        }

        String code = tokenService.generateToken(32);
        jdbc.update("""
                INSERT INTO user_session_handoff_codes
                  (code_hash, user_id, target_origin, code_challenge, issued_auth_version,
                   persistent, created_at, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6) + INTERVAL ? SECOND)
                """,
            sha256Hex(code), user.getId(), request.targetOrigin(), request.codeChallenge(),
            user.getAuthVersion() == null ? 0L : user.getAuthVersion(),
            request.persistent() == null || request.persistent(), TTL_SECONDS);
        return new IssueResponse(code, TTL_SECONDS);
    }

    /**
     * Failed attempts still commit the consumption: a guessed or intercepted code
     * can be tried only once.
     */
    @Transactional(noRollbackFor = {ResponseStatusException.class, BadCredentialsException.class})
    public LoginResponse exchange(String requestOrigin, ExchangeRequest request) {
        if (request.code() == null || !CODE.matcher(request.code()).matches()
            || request.codeVerifier() == null || !VERIFIER.matcher(request.codeVerifier()).matches()) {
            throw invalid();
        }
        List<Row> rows = jdbc.query("""
                SELECT id, user_id, target_origin, code_challenge, issued_auth_version, persistent,
                       consumed_at IS NULL AS unused, expires_at > UTC_TIMESTAMP(6) AS live
                FROM user_session_handoff_codes
                WHERE code_hash = ?
                FOR UPDATE
                """,
            (rs, i) -> new Row(
                rs.getLong("id"), rs.getInt("user_id"), rs.getString("target_origin"),
                rs.getString("code_challenge"), rs.getLong("issued_auth_version"),
                rs.getBoolean("persistent"), rs.getBoolean("unused"), rs.getBoolean("live")),
            sha256Hex(request.code()));
        if (rows.isEmpty() || !rows.get(0).unused()) {
            throw invalid();
        }
        Row row = rows.get(0);
        jdbc.update("UPDATE user_session_handoff_codes SET consumed_at = UTC_TIMESTAMP(6) WHERE id = ?", row.id());

        if (!row.live()
            || !Objects.equals(requestOrigin, row.targetOrigin())
            || !MessageDigest.isEqual(
                s256(request.codeVerifier()).getBytes(StandardCharsets.US_ASCII),
                row.codeChallenge().getBytes(StandardCharsets.US_ASCII))) {
            throw invalid();
        }
        User user = users.findByIdForUpdate(row.userId()).orElseThrow(SessionHandoffService::invalid);
        if (user.getAuthVersion() == null || user.getAuthVersion() != row.issuedAuthVersion()) {
            throw invalid();
        }
        authService.requireSessionEligible(user);
        return authService.issueSession(user, row.persistent());
    }

    @Scheduled(fixedDelayString = "${app.auth.session-handoff-cleanup-ms:3600000}")
    public void deleteExpired() {
        jdbc.update("DELETE FROM user_session_handoff_codes WHERE expires_at < UTC_TIMESTAMP(6) - INTERVAL 1 DAY");
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, INVALID);
    }

    static String s256(String verifier) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest(verifier));
    }

    static String sha256Hex(String value) {
        return HexFormat.of().formatHex(digest(value));
    }

    private static byte[] digest(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private record Row(
        long id, int userId, String targetOrigin, String codeChallenge,
        long issuedAuthVersion, boolean persistent, boolean unused, boolean live
    ) {
    }
}
