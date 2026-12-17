package com.Brafurries.API.auth.common;

import com.Brafurries.API.entity.user.*;
import com.Brafurries.API.repository.user.*;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class AccountCredentialServiceTest {
    UserRepository users = mock(UserRepository.class);
    UserRefreshTokenRepository sessions = mock(UserRefreshTokenRepository.class);
    UserTokenRepository oldTokens = mock(UserTokenRepository.class);
    UserAccountSecurityChallengeRepository challenges = mock(UserAccountSecurityChallengeRepository.class);
    PasswordEncoder passwords = mock(PasswordEncoder.class);
    TokenService tokens = mock(TokenService.class);
    JavaMailSender mail = mock(JavaMailSender.class);
    AccountCredentialService service = new AccountCredentialService(users, challenges, sessions, oldTokens,
        passwords, tokens, mail, "https://example.org", "mail@example.org");
    User owner = new User();
    UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken("old@gmail.com", null, List.of());
    String token = "a".repeat(64);

    @BeforeEach void setup() {
        owner.setId(7); owner.setEmail("old@gmail.com"); owner.setEmailVerifiedAt(LocalDateTime.now());
        owner.setAuthVersion(3L); owner.setPasswordHash("hash");
        auth.setDetails(new TokenService.AccountClaims(7, 3L));
        when(users.findByIdForUpdate(7)).thenReturn(Optional.of(owner));
        when(passwords.matches("correct", "hash")).thenReturn(true);
        when(tokens.generateToken(48)).thenReturn(token);
    }

    private UserAccountSecurityChallenge proof(String purpose) {
        UserAccountSecurityChallenge p = new UserAccountSecurityChallenge();
        p.setUser(owner); p.setPurpose(purpose); p.setAuthVersion(3L);
        p.setExpiresAt(Instant.now().plusSeconds(300)); return p;
    }

    @Test void passwordProofIsHashedAndDoesNotChangePassword() {
        assertEquals(token, service.verifyPassword(auth, "correct").ticket());
        verify(challenges).saveAndFlush(argThat(p -> p.getTokenHash().length() == 64
            && !p.getTokenHash().equals(token) && p.getAuthVersion() == 3L));
        assertEquals("hash", owner.getPasswordHash());
        verifyNoInteractions(sessions);
    }

    @Test void passwordChangeRequiresLiveAccountBoundProofAndRevokesSessions() {
        var proof = proof("PASSWORD_CHANGE");
        when(challenges.findByUserIdAndTokenHashAndPurposeAndUsedAtIsNull(eq(7), anyString(), eq("PASSWORD_CHANGE")))
            .thenReturn(Optional.of(proof));
        when(passwords.encode("new-password")).thenReturn("new-hash");
        assertEquals("RELOGIN_REQUIRED", service.changePassword(auth, token, "new-password", "new-password").status());
        assertEquals("new-hash", owner.getPasswordHash());
        assertEquals(4L, owner.getAuthVersion());
        assertNotNull(proof.getUsedAt());
        verify(sessions).deleteByUser(owner);
        verify(oldTokens).deleteByUserAndType(owner, UserTokenType.PASSWORD_RESET);
    }

    @Test void emailRequestKeepsCurrentAddressUntilRedemption() {
        assertEquals("VERIFICATION_SENT", service.requestEmail(auth, "new@example.org", "correct").status());
        assertEquals("old@gmail.com", owner.getEmail());
        verify(mail).send(any(SimpleMailMessage.class));
        verifyNoInteractions(sessions);
    }

    @Test void emailRedemptionPreservesOwnerAndClearsProofPayload() {
        var proof = proof("EMAIL_CHANGE"); proof.setTargetEmail("new@example.org");
        when(challenges.findByTokenHashAndPurpose(anyString(), eq("EMAIL_CHANGE"))).thenReturn(Optional.of(proof));
        when(challenges.findByUserIdAndTokenHashAndPurposeAndUsedAtIsNull(eq(7), anyString(), eq("EMAIL_CHANGE")))
            .thenReturn(Optional.of(proof));
        assertEquals("RELOGIN_REQUIRED", service.confirmEmail(token).status());
        assertEquals(7, owner.getId());
        assertEquals("new@example.org", owner.getEmail());
        assertNull(proof.getTargetEmail());
        verify(sessions).deleteByUser(owner);
    }

    @Test void staleProofAfterAnotherSecurityChangeIsRejected() {
        var proof = proof("PASSWORD_CHANGE"); proof.setAuthVersion(2L);
        when(challenges.findByUserIdAndTokenHashAndPurposeAndUsedAtIsNull(eq(7), anyString(), eq("PASSWORD_CHANGE")))
            .thenReturn(Optional.of(proof));
        assertThrows(ResponseStatusException.class, () -> service.changePassword(auth, token, "new-password", "new-password"));
        assertEquals("hash", owner.getPasswordHash());
        verifyNoInteractions(sessions);
    }
}
