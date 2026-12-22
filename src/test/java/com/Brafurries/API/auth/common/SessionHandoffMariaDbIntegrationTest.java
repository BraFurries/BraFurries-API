package com.Brafurries.API.auth.common;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.Brafurries.API.auth.common.dto.AuthDtos.LoginResponse;
import com.Brafurries.API.auth.common.dto.SessionHandoffDtos.ExchangeRequest;
import com.Brafurries.API.auth.common.dto.SessionHandoffDtos.IssueRequest;
import com.Brafurries.API.auth.social.SocialFrontendOriginPolicy;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.repository.user.UserRepository;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Real handoff SQL against the Database-owned migration at an exact reviewed SHA,
 * in a private disposable container with synthetic fixtures only.
 */
@EnabledIfEnvironmentVariable(named = "BRF_SESSION_HANDOFF_JDBC_INTEGRATION", matches = "true")
@Testcontainers
class SessionHandoffMariaDbIntegrationTest {
    private static final String CODDY = "https://coddy.brafurries.com.br";
    // RFC 7636 appendix B
    private static final String VERIFIER = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
    private static final String CHALLENGE = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM";

    @Container
    static MariaDBContainer<?> database = new MariaDBContainer<>("mariadb:10.6.28")
        .withDatabaseName("brf_session_handoff_disposable")
        .withUsername("brf_session_handoff_synthetic")
        .withPassword("brf_session_handoff_synthetic_password")
        .withInitScript("session_handoff_schema.sql");

    private JdbcTemplate jdbc;
    private UserRepository users;
    private AuthService auth;
    private SessionHandoffService service;
    private User alice;
    private final LoginResponse session = new LoginResponse("access", "refresh", "Bearer", 900, null);

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource(
            database.getJdbcUrl(), database.getUsername(), database.getPassword()));
        jdbc.update("DELETE FROM user_session_handoff_codes");
        jdbc.update("DELETE FROM users WHERE username LIKE 'handoff_synthetic_%'");
        jdbc.update("INSERT INTO users (username, email) VALUES ('handoff_synthetic_alice', 'alice@synthetic.invalid')");
        Integer id = jdbc.queryForObject(
            "SELECT id FROM users WHERE username='handoff_synthetic_alice'", Integer.class);

        alice = new User();
        alice.setId(id);
        alice.setEmail("alice@synthetic.invalid");
        alice.setAuthVersion(3L);

        users = mock(UserRepository.class);
        when(users.findByIdForUpdate(id)).thenReturn(Optional.of(alice));
        auth = mock(AuthService.class);
        when(auth.issueSession(any(), anyBoolean())).thenReturn(session);
        TokenService tokens = mock(TokenService.class);
        when(tokens.generateToken(32)).thenAnswer(i -> java.util.UUID.randomUUID().toString().replace("-", "")
            + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 11));
        service = new SessionHandoffService(jdbc, users, auth, tokens,
            new SocialFrontendOriginPolicy("https://brafurries.com.br"));
    }

    private Authentication signedIn(User user) {
        var token = new UsernamePasswordAuthenticationToken(user.getEmail(), "jwt",
            List.of(new SimpleGrantedAuthority("ROLE_USER")));
        token.setDetails(new TokenService.AccountClaims(user.getId(), user.getAuthVersion()));
        return token;
    }

    private String issue(Boolean persistent) {
        return service.issue(signedIn(alice), new IssueRequest(CODDY, CHALLENGE, "S256", persistent)).code();
    }

    private HttpStatus status(Runnable call) {
        var ex = assertThrows(ResponseStatusException.class, call::run);
        return HttpStatus.valueOf(ex.getStatusCode().value());
    }

    @Test
    void storesOnlyTheHashAndExchangesOnce() {
        String code = issue(null);
        assertEquals(0, jdbc.queryForObject(
            "SELECT COUNT(*) FROM user_session_handoff_codes WHERE code_hash = ?", Integer.class, code));
        assertEquals(1, jdbc.queryForObject(
            "SELECT COUNT(*) FROM user_session_handoff_codes WHERE code_hash = ? AND issued_auth_version = 3 "
                + "AND persistent = 1 AND expires_at > UTC_TIMESTAMP(6) "
                + "AND expires_at <= UTC_TIMESTAMP(6) + INTERVAL 61 SECOND",
            Integer.class, SessionHandoffService.sha256Hex(code)));

        assertSame(session, service.exchange(CODDY, new ExchangeRequest(code, VERIFIER)));
        verify(auth).issueSession(alice, true);
        // Once when issuing, once again when exchanging.
        verify(auth, times(2)).requireSessionEligible(alice);

        assertEquals(HttpStatus.UNAUTHORIZED, status(() -> service.exchange(CODDY, new ExchangeRequest(code, VERIFIER))));
        verify(auth, times(1)).issueSession(any(), anyBoolean());
    }

    @Test
    void nonPersistentSessionStaysNonPersistent() {
        String code = issue(false);
        service.exchange(CODDY, new ExchangeRequest(code, VERIFIER));
        verify(auth).issueSession(alice, false);
    }

    @Test
    void wrongVerifierBurnsTheCode() {
        String code = issue(true);
        String wrong = "x".repeat(43);
        assertEquals(HttpStatus.UNAUTHORIZED, status(() -> service.exchange(CODDY, new ExchangeRequest(code, wrong))));
        assertEquals(HttpStatus.UNAUTHORIZED, status(() -> service.exchange(CODDY, new ExchangeRequest(code, VERIFIER))));
        verify(auth, never()).issueSession(any(), anyBoolean());
    }

    @Test
    void otherOriginIsRejected() {
        String code = issue(true);
        assertEquals(HttpStatus.UNAUTHORIZED,
            status(() -> service.exchange("https://brafurries.com.br", new ExchangeRequest(code, VERIFIER))));
        assertEquals(HttpStatus.UNAUTHORIZED, status(() -> service.exchange(null, new ExchangeRequest(code, VERIFIER))));
        verify(auth, never()).issueSession(any(), anyBoolean());
    }

    @Test
    void expiredCodeIsRejected() {
        String code = issue(true);
        jdbc.update("UPDATE user_session_handoff_codes SET expires_at = UTC_TIMESTAMP(6) - INTERVAL 1 SECOND");
        assertEquals(HttpStatus.UNAUTHORIZED, status(() -> service.exchange(CODDY, new ExchangeRequest(code, VERIFIER))));
        verify(auth, never()).issueSession(any(), anyBoolean());
    }

    @Test
    void securityChangeAfterIssueInvalidatesTheCode() {
        String code = issue(true);
        alice.setAuthVersion(4L);
        assertEquals(HttpStatus.UNAUTHORIZED, status(() -> service.exchange(CODDY, new ExchangeRequest(code, VERIFIER))));
        verify(auth, never()).issueSession(any(), anyBoolean());
    }

    @Test
    void unknownOrMalformedCodesAreRejected() {
        assertEquals(HttpStatus.UNAUTHORIZED,
            status(() -> service.exchange(CODDY, new ExchangeRequest("y".repeat(43), VERIFIER))));
        assertEquals(HttpStatus.UNAUTHORIZED,
            status(() -> service.exchange(CODDY, new ExchangeRequest("short", VERIFIER))));
    }

    @Test
    void issueOnlyForCoddyWithS256AndAStillCurrentToken() {
        Authentication current = signedIn(alice);
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> service.issue(current,
            new IssueRequest("https://evil.example", CHALLENGE, "S256", true))));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> service.issue(current,
            new IssueRequest(CODDY, CHALLENGE, "plain", true))));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> service.issue(current,
            new IssueRequest(CODDY, "short", "S256", true))));

        User stale = new User();
        stale.setId(alice.getId());
        stale.setEmail(alice.getEmail());
        stale.setAuthVersion(2L);
        assertEquals(HttpStatus.UNAUTHORIZED, status(() -> service.issue(signedIn(stale),
            new IssueRequest(CODDY, CHALLENGE, "S256", true))));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM user_session_handoff_codes", Integer.class));
    }

    @Test
    void issueIsRateLimitedPerAccount() {
        for (int i = 0; i < SessionHandoffService.MAX_CODES_PER_MINUTE; i++) {
            issue(true);
        }
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, status(() -> issue(true)));
    }

    @Test
    void cleanupKeepsRecentRows() {
        issue(true);
        String old = issue(true);
        jdbc.update("UPDATE user_session_handoff_codes SET expires_at = UTC_TIMESTAMP(6) - INTERVAL 2 DAY "
            + "WHERE code_hash = ?", SessionHandoffService.sha256Hex(old));
        service.deleteExpired();
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM user_session_handoff_codes", Integer.class));
    }

    @Test
    void s256MatchesRfc7636() {
        assertEquals(CHALLENGE, SessionHandoffService.s256(VERIFIER));
    }
}
