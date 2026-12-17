package com.Brafurries.API.auth.common;

import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.entity.user.UserAccountSecurityChallenge;
import com.Brafurries.API.entity.user.UserTokenType;
import com.Brafurries.API.repository.user.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AccountCredentialService {
    private static final Logger LOG = LoggerFactory.getLogger(AccountCredentialService.class);
    private static final String PASSWORD = "PASSWORD_CHANGE";
    private static final String EMAIL = "EMAIL_CHANGE";
    private final UserRepository users;
    private final UserAccountSecurityChallengeRepository challenges;
    private final UserRefreshTokenRepository refreshTokens;
    private final UserTokenRepository userTokens;
    private final PasswordEncoder passwords;
    private final TokenService tokens;
    private final JavaMailSender mail;
    private final String frontendUrl;
    private final String mailFrom;

    public AccountCredentialService(UserRepository users, UserAccountSecurityChallengeRepository challenges,
        UserRefreshTokenRepository refreshTokens, UserTokenRepository userTokens, PasswordEncoder passwords,
        TokenService tokens, JavaMailSender mail, @Value("${app.frontend-url}") String frontendUrl,
        @Value("${spring.mail.username}") String mailFrom) {
        this.users = users; this.challenges = challenges; this.refreshTokens = refreshTokens;
        this.userTokens = userTokens; this.passwords = passwords; this.tokens = tokens;
        this.mail = mail; this.frontendUrl = frontendUrl; this.mailFrom = mailFrom;
    }

    public record Proof(String ticket) {}
    public record Result(String status, Integer userId) {
        public Result(String status) { this(status, null); }
    }

    @Transactional
    public Proof verifyPassword(Authentication auth, String currentPassword) {
        User actor = lockedActor(auth);
        requirePassword(actor, currentPassword);
        return new Proof(issue(actor, PASSWORD, null, 300));
    }

    @Transactional
    public Result changePassword(Authentication auth, String ticket, String password, String confirmation) {
        User actor = lockedActor(auth);
        if (password == null || password.length() < 8 || password.getBytes(StandardCharsets.UTF_8).length > 72
            || !password.equals(confirmation)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Confirme uma senha de 8 a 72 bytes");
        }
        UserAccountSecurityChallenge proof = lockedProof(actor, PASSWORD, ticket);
        actor.setPasswordHash(passwords.encode(password));
        complete(actor, proof);
        return new Result("RELOGIN_REQUIRED");
    }

    @Transactional
    public Result requestEmail(Authentication auth, String newEmail, String password) {
        User actor = lockedActor(auth);
        requirePassword(actor, password);
        if (actor.getEmailVerifiedAt() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "LOCAL_EMAIL_CONFIRMATION_REQUIRED");
        }
        String email = newEmail == null ? "" : newEmail.trim().toLowerCase(Locale.ROOT);
        if (email.length() > 255 || !email.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$") || email.equalsIgnoreCase(actor.getEmail())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Informe um novo e-mail válido");
        }
        ensureAvailable(email, actor);
        Instant cutoff = Instant.now().minusSeconds(60);
        if (challenges.findByUserIdAndPurposeAndUsedAtIsNull(actor.getId(), EMAIL).stream()
            .anyMatch(proof -> proof.getCreatedAt().isAfter(cutoff))) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Aguarde um minuto para solicitar outro link");
        }
        String token = issue(actor, EMAIL, email, 1800);
        SimpleMailMessage msg = new SimpleMailMessage();
        msg.setFrom(mailFrom); msg.setTo(email);
        msg.setSubject("BraFurries - Confirmar novo e-mail");
        msg.setText("Confirme seu novo e-mail em " + frontendUrl + "/confirm-email?change=1&token=" + token
            + "\nO link vale por 30 minutos. Seu e-mail anterior permanece ativo até a confirmação.");
        try { mail.send(msg); }
        catch (MailException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Não foi possível enviar a confirmação", ex);
        }
        return new Result("VERIFICATION_SENT");
    }

    @Transactional
    public Result confirmEmail(String token) {
        String hash = digest(token);
        // Read only to find the owner. Lock account first, then re-check the live
        // unused proof with a locking query; a race cannot consume it twice.
        UserAccountSecurityChallenge candidate = challenges.findByTokenHashAndPurpose(hash, EMAIL)
            .orElseThrow(AccountCredentialService::invalidProof);
        User actor = users.findByIdForUpdate(candidate.getUser().getId())
            .orElseThrow(AccountCredentialService::invalidProof);
        UserAccountSecurityChallenge proof = lockedProof(actor, EMAIL, token);
        String email = proof.getTargetEmail();
        if (email == null || actor.getEmailVerifiedAt() == null) throw invalidProof();
        ensureAvailable(email, actor);
        actor.setEmail(email);
        actor.setEmailVerifiedAt(LocalDateTime.now(ZoneOffset.UTC));
        complete(actor, proof);
        return new Result("RELOGIN_REQUIRED", actor.getId());
    }

    private User lockedActor(Authentication auth) {
        if (auth == null || !auth.isAuthenticated() || !(auth.getDetails() instanceof TokenService.AccountClaims claims)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sessão inválida");
        }
        User user = users.findByIdForUpdate(claims.userId())
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sessão inválida"));
        if (user.getMergedIntoUser() != null || !Objects.equals(user.getEmail(), auth.getName())
            || user.getAuthVersion() == null || user.getAuthVersion() != claims.longValue()
            || userTokens.existsByUserAndTypeAndUsedAtIsNullAndRevokedAtIsNull(user, UserTokenType.EMAIL_VERIFICATION)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sessão inválida");
        }
        return user;
    }

    private void requirePassword(User actor, String password) {
        if (password == null || actor.getPasswordHash() == null || actor.getPasswordHash().isBlank()
            || !passwords.matches(password, actor.getPasswordHash())) {
            throw new BadCredentialsException("Senha atual incorreta");
        }
    }

    private String issue(User actor, String purpose, String email, long lifetime) {
        // Replace outstanding proofs rather than keeping parallel valid challenges.
        challenges.deleteAll(challenges.findByUserIdAndPurposeAndUsedAtIsNull(actor.getId(), purpose));
        String ticket = tokens.generateToken(48);
        Instant now = Instant.now();
        UserAccountSecurityChallenge proof = new UserAccountSecurityChallenge();
        proof.setUser(actor); proof.setAuthVersion(actor.getAuthVersion()); proof.setPurpose(purpose);
        proof.setTokenHash(digest(ticket)); proof.setTargetEmail(email);
        proof.setCreatedAt(now); proof.setExpiresAt(now.plusSeconds(lifetime));
        challenges.saveAndFlush(proof);
        return ticket;
    }

    private UserAccountSecurityChallenge lockedProof(User actor, String purpose, String token) {
        UserAccountSecurityChallenge proof = challenges.findByUserIdAndTokenHashAndPurposeAndUsedAtIsNull(actor.getId(), digest(token), purpose)
            .orElseThrow(AccountCredentialService::invalidProof);
        if (!Objects.equals(actor.getId(), proof.getUser().getId()) || actor.getMergedIntoUser() != null
            || !Objects.equals(actor.getAuthVersion(), proof.getAuthVersion())
            || proof.getUsedAt() != null || !proof.getExpiresAt().isAfter(Instant.now())) {
            throw invalidProof();
        }
        return proof;
    }

    private void ensureAvailable(String email, User actor) {
        if (users.findByEmail(email).filter(user -> !Objects.equals(user.getId(), actor.getId())).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "E-mail indisponível");
        }
        // users.email UNIQUE is the final race-safety boundary at flush/commit.
    }

    private void complete(User actor, UserAccountSecurityChallenge proof) {
        long version = actor.getAuthVersion() == null ? -1 : actor.getAuthVersion();
        if (version < 0 || version == Long.MAX_VALUE) throw invalidProof();
        actor.setAuthVersion(version + 1);
        users.saveAndFlush(actor);
        refreshTokens.deleteByUser(actor);
        userTokens.deleteByUserAndType(actor, UserTokenType.PASSWORD_RESET);
        proof.setUsedAt(Instant.now());
        proof.setTargetEmail(null);
        challenges.save(proof);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            int userId = actor.getId();
            String purpose = proof.getPurpose();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() {
                    LOG.info("ACCOUNT_CREDENTIAL_CHANGED user_id={} purpose={}", userId, purpose);
                }
            });
        }
    }

    @Scheduled(fixedDelayString = "${app.auth.account-security-cleanup-ms:3600000}")
    @Transactional
    public void cleanup() {
        challenges.deleteByExpiresAtBeforeAndUsedAtIsNull(Instant.now());
    }

    private static String digest(String ticket) {
        if (ticket == null || !ticket.matches("[A-Za-z0-9_-]{64}")) throw invalidProof();
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(ticket.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    private static ResponseStatusException invalidProof() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Confirmação inválida ou expirada");
    }
}
