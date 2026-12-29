package com.Brafurries.API.user;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.entity.user.UserSocialIdentity;
import com.Brafurries.API.repository.user.UserRepository;
import com.Brafurries.API.repository.user.UserSocialIdentityRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.util.Map;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Full Spring web-context boot against the pinned, disposable Database baseline.
 *
 * Opt-in only: the canonical SQL is copied from the Database checkout by CI,
 * never from a live database. MockMvc does not bind an external HTTP listener.
 * The test never starts Discord, Coddy, a production database or a deployment.
 */
@EnabledIfEnvironmentVariable(named = "BRF_BASELINE_JPA_INTEGRATION", matches = "true")
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.open-in-view=false",
    "jwt.base-key=brf-disposable-integration-only-not-a-real-secret-32bytes",
    "spring.task.scheduling.enabled=false",
    "app.guild-automation.enabled=false",
    "management.health.mail.enabled=false", // SMTP is replaced by a captured-message mock in this disposable test
    "app.announcements.discord.enabled=false",
    "app.announcements.telegram.enabled=false",
    "discord_token=",
    "app.bot.base-url=http://127.0.0.1:9"
})
class BaselineSchemaFullContextMariaDbIntegrationTest {

    @Container
    @ServiceConnection
    static MariaDBContainer<?> database = new MariaDBContainer<>("mariadb:10.6.28")
        .withDatabaseName("brf_disposable_full_context")
        .withUsername("brf_synthetic_test")
        .withPassword("brf_synthetic_test_only")
        .withInitScript("brafurries_schema_baseline.sql");

    @Autowired private JdbcTemplate jdbc;
    @Autowired private MockMvc mvc;
    @Autowired private UserRepository users;
    @Autowired private UserSocialIdentityRepository identities;
    @Autowired private PasswordEncoder passwords;
    @Autowired private ObjectMapper json;
    @MockitoBean private JavaMailSender mail;


    @Test
    void startsFullWebContextAndServesPublicMetadataWithCanonicalDatabase() throws Exception {
        Integer tables = jdbc.queryForObject(
            "SELECT COUNT(*) FROM information_schema.TABLES " +
            "WHERE TABLE_SCHEMA=DATABASE() AND TABLE_TYPE='BASE TABLE'",
            Integer.class
        );
        assertEquals(114, tables);
        assertEquals(2, jdbc.queryForObject(
            "SELECT COUNT(*) FROM information_schema.TABLES " +
            "WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME IN " +
            "('user_social_login_events', 'user_social_login_proofs')", Integer.class));
        mvc.perform(get("/meta/locales")).andExpect(status().isOk());
        // Only the approved-events listing is public; event details need an account.
        mvc.perform(get("/public/events")).andExpect(status().isOk());
        mvc.perform(get("/public/events").param("upcoming", "true")).andExpect(status().isOk());
        mvc.perform(get("/public/events/1")).andExpect(status().isNotFound());
        mvc.perform(get("/events/1")).andExpect(status().isUnauthorized());
    }
    @Test
    void credentialsAndProviderPolicyWorkThroughHttpWithDisposableAccountAndMail() throws Exception {
        String oldEmail = "credential-owner@gmail.com";
        String newEmail = "credential-owner@example.test";
        String oldPassword = "SyntheticOldPassword-123";
        String newPassword = "SyntheticNewPassword-456";
        User owner = createAccount(oldEmail, oldPassword);
        Long googleId = identity(owner, "google", "synthetic-google-credential-owner");
        String syntheticDiscordSubject = "99" + "1234567890" + "123456";
        Long discordId = identity(owner, "discord", syntheticDiscordSubject);

        JsonNode initial = login(oldEmail, oldPassword);
        String initialAccess = access(initial);
        mvc.perform(post("/user/me/social-logins/" + googleId + "/unlink")
            .header("Authorization", "Bearer " + initialAccess)
            .contentType(MediaType.APPLICATION_JSON).content(body("password", oldPassword)))
            .andExpect(status().isConflict());
        mvc.perform(post("/user/me/social-logins/" + discordId + "/unlink")
            .header("Authorization", "Bearer " + initialAccess)
            .contentType(MediaType.APPLICATION_JSON).content(body("password", oldPassword)))
            .andExpect(status().isConflict());

        mvc.perform(post("/user/me/social-logins/" + googleId + "/disable")
            .header("Authorization", "Bearer " + initialAccess)
            .contentType(MediaType.APPLICATION_JSON).content(body("password", oldPassword)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RELOGIN_REQUIRED"));
        assertEquals(0, jdbc.queryForObject("SELECT login_enabled FROM user_social_identities WHERE id=?", Integer.class, googleId));
        assertEquals("synthetic-google-credential-owner",
            jdbc.queryForObject("SELECT provider_subject FROM user_social_identities WHERE id=?", String.class, googleId));
        mvc.perform(get("/user/ping").header("Authorization", "Bearer " + initialAccess))
            .andExpect(status().isUnauthorized());

        JsonNode second = login(oldEmail, oldPassword);
        String beforeEmailChange = access(second);
        mvc.perform(post("/user/me/credentials/email").header("Authorization", "Bearer " + beforeEmailChange)
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("email", newEmail, "password", oldPassword))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("VERIFICATION_SENT"));
        assertEquals(oldEmail, users.findById(owner.getId()).orElseThrow().getEmail());
        ArgumentCaptor<SimpleMailMessage> sent = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mail).send(sent.capture());
        assertArrayEquals(new String[]{newEmail}, sent.getValue().getTo());
        String text = sent.getValue().getText();
        var tokenMatch = java.util.regex.Pattern.compile("token=([A-Za-z0-9_-]{64})").matcher(text);
        assertTrue(tokenMatch.find());
        String emailProof = tokenMatch.group(1);

        mvc.perform(post("/auth/confirm-email-change").contentType(MediaType.APPLICATION_JSON)
            .content(body("token", emailProof)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.userId").value(owner.getId()));
        assertEquals(newEmail, users.findById(owner.getId()).orElseThrow().getEmail());
        mvc.perform(post("/auth/confirm-email-change").contentType(MediaType.APPLICATION_JSON)
            .content(body("token", emailProof))).andExpect(status().isBadRequest());
        mvc.perform(get("/user/ping").header("Authorization", "Bearer " + beforeEmailChange))
            .andExpect(status().isUnauthorized());
        mvc.perform(post("/auth/refresh").contentType(MediaType.APPLICATION_JSON)
            .content(body("refresh_token", second.get("refresh_token").asText())))
            .andExpect(status().isUnauthorized());

        // A different account may register the released address; old JWTs must not become its identity.
        User replacement = createAccount(oldEmail, oldPassword);
        assertNotEquals(owner.getId(), replacement.getId());
        mvc.perform(get("/user/me/social-logins").header("Authorization", "Bearer " + beforeEmailChange))
            .andExpect(status().isUnauthorized());
        mvc.perform(get("/user/me/social-logins").header("Authorization", "Bearer " + access(login(oldEmail, oldPassword))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));

        String current = access(login(newEmail, oldPassword));
        mvc.perform(post("/user/me/social-logins/" + googleId + "/unlink")
            .header("Authorization", "Bearer " + current)
            .contentType(MediaType.APPLICATION_JSON).content(body("password", oldPassword)))
            .andExpect(status().isOk());
        assertNull(jdbc.queryForObject("SELECT provider_subject FROM user_social_identities WHERE id=?", String.class, googleId));
        assertEquals("synthetic-google-credential-owner", jdbc.queryForObject(
            "SELECT unlinked_provider_subject FROM user_social_identities WHERE id=?", String.class, googleId));
        assertEquals(syntheticDiscordSubject, jdbc.queryForObject(
            "SELECT provider_subject FROM user_social_identities WHERE id=?", String.class, discordId));

        String passwordAccess = access(login(newEmail, oldPassword));
        var verify = mvc.perform(post("/user/me/credentials/password/verify")
            .header("Authorization", "Bearer " + passwordAccess)
            .contentType(MediaType.APPLICATION_JSON).content(body("password", oldPassword)))
            .andExpect(status().isOk()).andReturn();
        String passwordProof = json.readTree(verify.getResponse().getContentAsString()).get("ticket").asText();
        mvc.perform(post("/user/me/credentials/password").header("Authorization", "Bearer " + passwordAccess)
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("ticket", passwordProof, "password", newPassword, "confirmation", newPassword))))
            .andExpect(status().isOk());
        mvc.perform(get("/user/ping").header("Authorization", "Bearer " + passwordAccess))
            .andExpect(status().isUnauthorized());
        mvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("email", newEmail, "password", oldPassword))))
            .andExpect(status().isUnauthorized());
        assertNotNull(access(login(newEmail, newPassword)));
        assertTrue(passwords.matches(newPassword, users.findById(owner.getId()).orElseThrow().getPasswordHash()));
    }

    private User createAccount(String email, String password) {
        User user = new User();
        user.setEmail(email);
        user.setDisplayName("Synthetic security test");
        user.setEmailVerifiedAt(LocalDateTime.now());
        user.setPasswordHash(passwords.encode(password));
        return users.saveAndFlush(user);
    }

    private Long identity(User user, String provider, String subject) {
        UserSocialIdentity identity = new UserSocialIdentity();
        identity.setUser(user);
        identity.setProvider(provider);
        identity.setProviderSubject(subject);
        return identities.saveAndFlush(identity).getId();
    }

    private JsonNode login(String email, String password) throws Exception {
        var result = mvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("email", email, "password", password, "rememberMe", true))))
            .andExpect(status().isOk()).andReturn();
        return json.readTree(result.getResponse().getContentAsString());
    }

    private String access(JsonNode login) { return login.get("access_token").asText(); }
    private String body(String key, String value) throws Exception {
        return json.writeValueAsString(Map.of(key, value));
    }
}
