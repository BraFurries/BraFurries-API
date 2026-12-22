package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.GuildFormDtos.*;
import static com.Brafurries.API.user.dto.GuildManagementDtos.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.Brafurries.API.entity.community.Community;
import com.Brafurries.API.entity.community.CommunityAuditLog;
import com.Brafurries.API.entity.community.CommunityDiscord;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.Brafurries.API.repository.community.CommunityDiscordRepository;
import com.Brafurries.API.repository.user.UserDiscordRepository;
import com.Brafurries.API.repository.user.UserRepository;
import com.Brafurries.API.user.GuildManagementAccessService.AuthorizedGuild;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Forms against the Database-owned schema at an exact reviewed SHA. Coddy is always a double:
 * no Discord effect can happen, and responses are inserted the way Coddy records them.
 */
@EnabledIfEnvironmentVariable(named = "BRF_FORM_JDBC_INTEGRATION", matches = "true")
@Testcontainers
class GuildFormMariaDbIntegrationTest {
    private static final String GUILD = "880000000000000001";
    private static final String OTHER = "880000000000000002";
    private static final long GUILD_ID = Long.parseLong(GUILD);
    private static final long DISCORD = 900000000000000000L;
    private static final GuildOperationException DOWN =
        new GuildOperationException(HttpStatus.SERVICE_UNAVAILABLE, "discord_uncertain", "?");

    @Container
    static MariaDBContainer<?> database = new MariaDBContainer<>("mariadb:10.6.28")
        .withDatabaseName("brf_form_disposable")
        .withUsername("brf_form_synthetic")
        .withPassword("brf_form_synthetic_password")
        .withInitScript("form_schema.sql");

    private final Authentication ana = new UsernamePasswordAuthenticationToken("ana@example.test", "n/a", List.of());
    private final CoddyFormClient coddy = mock(CoddyFormClient.class);
    private final List<CommunityAuditLog> audited = new ArrayList<>();
    private JdbcTemplate jdbc;
    private GuildFormService forms;
    private int personId;
    private long interactions;

    @BeforeEach
    void setUp() {
        SingleConnectionDataSource dataSource = new SingleConnectionDataSource(
            database.getJdbcUrl(), database.getUsername(), database.getPassword(), true);
        jdbc = new JdbcTemplate(dataSource);
        for (String table : List.of("guild_form_responses", "guild_form_versions", "guild_forms", "user_community_status",
            "user_discord", "community_discord", "communities", "users")) {
            jdbc.update("DELETE FROM " + table + " WHERE 1=1");
        }
        GuildManagementAccessService access = mock(GuildManagementAccessService.class);
        CommunityDiscordRepository links = mock(CommunityDiscordRepository.class);
        for (String guild : List.of(GUILD, OTHER)) {
            jdbc.update("INSERT INTO communities (name) VALUES (?)", "Synthetic " + guild);
            int community = jdbc.queryForObject("SELECT MAX(id) FROM communities", Integer.class);
            jdbc.update("INSERT INTO community_discord (community_id, guild_id, name, active) VALUES (?, ?, ?, 1)",
                community, Long.parseLong(guild), "g" + guild);
            Community entity = new Community();
            entity.setId(community);
            CommunityDiscord link = new CommunityDiscord();
            link.setCommunity(entity);
            link.setGuildId(Long.parseLong(guild));
            link.setActive(true);
            when(links.findByGuildId(Long.parseLong(guild))).thenReturn(Optional.of(link));
            when(access.authorize(ana, guild)).thenReturn(new AuthorizedGuild(DISCORD, new GuildResources(guild,
                List.of(new GuildRole("555", "Artista", 2, false, true, false, true),
                    new GuildRole("556", "Admin", 3, false, true, true, true)),
                List.of(new GuildChannel("777", "inscricoes", "text", null), new GuildChannel("779", "equipe", "text", null)),
                List.of(), new BotCapabilities(true, true, true, List.of()))));
        }
        User user = new User();
        user.setId(person(0));
        personId = person(1);
        UserRepository users = mock(UserRepository.class);
        when(users.findByEmail("ana@example.test")).thenReturn(Optional.of(user));
        CommunityAuditLogRepository audits = mock(CommunityAuditLogRepository.class);
        when(audits.save(any())).thenAnswer(call -> {
            audited.add(call.getArgument(0));
            return call.getArgument(0);
        });
        ObjectMapper json = new ObjectMapper().findAndRegisterModules();
        forms = new GuildFormService(access,
            new GuildActorService(access, links, audits, users, mock(UserDiscordRepository.class), json), coddy,
            new GuildFormStore(jdbc), json, new DataSourceTransactionManager(dataSource));
        when(coddy.publish(anyLong(), anyLong(), eq(DISCORD))).thenReturn(888L);
    }

    private int person(int number) {
        jdbc.update("INSERT INTO users (username, display_name) VALUES (?, ?)", "p" + number, "Pessoa " + number);
        int id = jdbc.queryForObject("SELECT MAX(id) FROM users", Integer.class);
        jdbc.update("INSERT INTO user_discord (user_id, discord_user_id, username, display_name) VALUES (?, ?, ?, ?)",
            id, DISCORD + number, "p" + number, "Pessoa " + number);
        return id;
    }

    private static FormQuestion question(String label) {
        return new FormQuestion(null, "SHORT", label, " ", true, null, null);
    }

    private static FormRequest request(String channel, String role, String closesAt, FormQuestion... questions) {
        return new FormRequest("Inscrição", null, "Participar", channel, "779", true, true, role, null, "COOLDOWN", 24, closesAt,
            List.of(questions));
    }

    private GuildForm open() {
        GuildForm form = forms.save(ana, GUILD, null, request("777", "555", null, question("Nome")));
        return forms.publish(ana, GUILD, form.id());
    }

    private long answer(GuildForm form, String text) {
        jdbc.update("""
            INSERT INTO guild_form_responses
                (form_id,version_id,user_id,discord_user_id,interaction_id,answers_json,status,created_at,updated_at)
            SELECT form_id,id,?,?,?,?,'PENDING',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6)
            FROM guild_form_versions WHERE form_id=? ORDER BY number DESC LIMIT 1
            """, personId, DISCORD + 1, ++interactions, "{\"q1\":[\"" + text + "\"]}", form.id());
        return jdbc.queryForObject("SELECT MAX(id) FROM guild_form_responses", Long.class);
    }

    private FormResponse only(GuildForm form) {
        return forms.responses(ana, GUILD, form.id(), null, null).responses().getFirst();
    }

    private static HttpStatus status(Runnable call) {
        return HttpStatus.valueOf(assertThrows(ResponseStatusException.class, call::run).getStatusCode().value());
    }

    @Test void savesADraftAndPublishesIt() {
        GuildForm draft = forms.save(ana, GUILD, null, request("777", "555", null, question(" Nome ")));
        assertEquals("DRAFT", draft.status());
        assertEquals(new FormQuestion("q1", "SHORT", "Nome", null, true, null, null), draft.questions().getFirst());
        assertEquals("Artista", draft.approvedRoleName());
        assertEquals("Pessoa 0", draft.updatedByName());
        verifyNoInteractions(coddy);
        GuildForm open = forms.publish(ana, GUILD, draft.id());
        assertEquals("OPEN", open.status());
        assertEquals("888", open.messageId());
        assertEquals("CLOSED", forms.close(ana, GUILD, draft.id()).status());
        verify(coddy).refresh(GUILD_ID, draft.id());
        assertEquals("OPEN", forms.publish(ana, GUILD, draft.id()).status());
    }

    @Test void failedPublicationReturnsToHowItWas() {
        GuildForm draft = forms.save(ana, GUILD, null, request("777", null, null, question("Nome")));
        when(coddy.publish(anyLong(), anyLong(), anyLong()))
            .thenThrow(new GuildOperationException(HttpStatus.FORBIDDEN, "actor_cannot_send", "não")).thenThrow(DOWN);
        assertEquals(HttpStatus.FORBIDDEN, status(() -> forms.publish(ana, GUILD, draft.id())));
        GuildForm after = forms.list(ana, GUILD).getFirst();
        assertEquals("DRAFT", after.status());
        assertNull(after.problem());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, status(() -> forms.publish(ana, GUILD, draft.id())));
        assertNotNull(forms.list(ana, GUILD).getFirst().problem());
        jdbc.update("UPDATE guild_forms SET status='PUBLISHING',updated_at=UTC_TIMESTAMP(6)-INTERVAL 6 MINUTE");
        forms.advance();
        assertEquals("DRAFT", forms.list(ana, GUILD).getFirst().status());
    }

    @Test void editingQuestionsKeepsOldResponsesReadableAndOtherEditsAddNoVersion() {
        GuildForm form = open();
        answer(form, "Bia");
        forms.save(ana, GUILD, form.id(), request("777", "555", null, question("Nome")));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM guild_form_versions", Integer.class));
        GuildForm edited = forms.save(ana, GUILD, form.id(), request("777", "555", null, question("Apelido"), question("Cidade")));
        assertEquals(2, edited.questions().size());
        assertEquals(1, edited.responseCount());
        assertEquals("OPEN", edited.status());
        assertEquals("Nome", only(form).questions().getFirst().label());
        assertEquals(List.of("Bia"), only(form).answers().get("q1"));
        verify(coddy, times(2)).refresh(GUILD_ID, form.id());
        assertEquals(HttpStatus.CONFLICT, status(() -> forms.save(ana, GUILD, form.id(), request("779", null, null, question("Nome")))));
    }

    @Test void refusesWhatDiscordOrTheServerCannotAccept() {
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY,
            status(() -> forms.save(ana, GUILD, null, request("777", "556", null, question("Nome")))));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> forms.save(ana, GUILD, null, request("778", null, null, question("Nome")))));
        assertEquals(HttpStatus.BAD_REQUEST,
            status(() -> forms.save(ana, GUILD, null, request("777", null, "2020-01-01T10:00", question("Nome")))));
        assertTrue(forms.list(ana, GUILD).isEmpty());
    }

    @Test void anUnchangedRoleThatBecameUnsafeDoesNotBlockOtherEdits() {
        GuildForm form = open();
        jdbc.update("UPDATE guild_forms SET approved_role_id=556,approved_role_name='Admin'");
        assertEquals("Admin", forms.save(ana, GUILD, form.id(), request("777", "556", null, question("Nome"))).approvedRoleName());
    }

    @Test void deadlineClosesTheForm() {
        String soon = LocalDateTime.now(GuildMessageService.ZONE).plusDays(1).truncatedTo(ChronoUnit.MINUTES).toString();
        GuildForm form = forms.save(ana, GUILD, null, request("777", null, soon, question("Nome")));
        forms.publish(ana, GUILD, form.id());
        forms.advance();
        assertEquals("OPEN", forms.list(ana, GUILD).getFirst().status());
        jdbc.update("UPDATE guild_forms SET closes_at=UTC_TIMESTAMP(6)-INTERVAL 1 SECOND");
        forms.advance();
        assertEquals("CLOSED", forms.list(ana, GUILD).getFirst().status());
        verify(coddy).refresh(GUILD_ID, form.id());
        assertEquals(HttpStatus.CONFLICT, status(() -> forms.publish(ana, GUILD, form.id())));
    }

    @Test void approvalGivesTheRoleAndNotifiesOnce() {
        GuildForm form = open();
        long response = answer(form, "segredo");
        FormResponse decided = forms.decide(ana, GUILD, form.id(), response, new DecisionRequest(true, " Bem-vinda "));
        assertEquals("APPROVED", decided.status());
        assertEquals("Bem-vinda", decided.decisionReason());
        assertEquals("Pessoa 0", decided.decidedByName());
        assertEquals("Pessoa 1", decided.personName());
        assertEquals("DONE", decided.roleStatus());
        assertEquals("DONE", decided.noticeStatus());
        assertEquals(HttpStatus.CONFLICT,
            status(() -> forms.decide(ana, GUILD, form.id(), response, new DecisionRequest(false, null))));
        forms.advance();
        verify(coddy, times(1)).giveRole(GUILD_ID, response);
        verify(coddy, times(1)).notifyDecision(GUILD_ID, response);
        assertTrue(audited.stream().noneMatch(entry -> entry.getMetadata().contains("segredo") || entry.getMetadata().contains("Bem-vinda")));
    }

    @Test void rejectionNeverGivesTheRole() {
        GuildForm form = open();
        FormResponse decided = forms.decide(ana, GUILD, form.id(), answer(form, "x"), new DecisionRequest(false, null));
        assertEquals("REJECTED", decided.status());
        assertEquals("NONE", decided.roleStatus());
        verify(coddy, never()).giveRole(anyLong(), anyLong());
    }

    @Test void effectsWaitForCoddyAndDoubtfulNoticeIsNeverRepeated() {
        GuildForm form = open();
        long response = answer(form, "x");
        doThrow(DOWN).doNothing().when(coddy).refreshResponse(anyLong(), anyLong());
        doThrow(DOWN).when(coddy).notifyDecision(anyLong(), anyLong());
        FormResponse waiting = forms.decide(ana, GUILD, form.id(), response, new DecisionRequest(true, null));
        assertEquals("PENDING", waiting.roleStatus());
        assertEquals("PENDING", waiting.noticeStatus());
        forms.advance();
        forms.advance();
        assertEquals("DONE", only(form).roleStatus());
        assertEquals("UNCONFIRMED", only(form).noticeStatus());
        verify(coddy, times(1)).notifyDecision(GUILD_ID, response);
    }

    @Test void refusedRoleIsExplainedAndCanBeTriedAgain() {
        GuildForm form = open();
        long response = answer(form, "x");
        doThrow(new GuildOperationException(HttpStatus.CONFLICT, "role_not_grantable", "não")).doNothing()
            .when(coddy).giveRole(anyLong(), anyLong());
        FormResponse failed = forms.decide(ana, GUILD, form.id(), response, new DecisionRequest(true, null));
        assertEquals("FAILED", failed.roleStatus());
        assertTrue(failed.problem().contains("cargo não foi entregue"));
        assertEquals("DONE", failed.noticeStatus());
        FormResponse fixed = forms.retryRole(ana, GUILD, form.id(), response);
        assertEquals("DONE", fixed.roleStatus());
        assertNull(fixed.problem());
        assertEquals(HttpStatus.CONFLICT, status(() -> forms.retryRole(ana, GUILD, form.id(), response)));
        verify(coddy, times(1)).notifyDecision(GUILD_ID, response);
    }

    @Test void anotherServerReachesNothing() {
        GuildForm form = open();
        long response = answer(form, "x");
        assertTrue(forms.list(ana, OTHER).isEmpty());
        for (Runnable call : List.<Runnable>of(
            () -> forms.save(ana, OTHER, form.id(), request("777", null, null, question("Nome"))),
            () -> forms.publish(ana, OTHER, form.id()), () -> forms.close(ana, OTHER, form.id()),
            () -> forms.delete(ana, OTHER, form.id()), () -> forms.responses(ana, OTHER, form.id(), null, null),
            () -> forms.decide(ana, OTHER, form.id(), response, new DecisionRequest(true, null)))) {
            assertEquals(HttpStatus.NOT_FOUND, status(call));
        }
        assertEquals("PENDING", only(form).status());
    }

    @Test void deletingRemovesTheMessageFirstAndKeepsResponses() {
        GuildForm form = open();
        answer(form, "x");
        doThrow(DOWN).doNothing().when(coddy).withdraw(anyLong(), anyLong());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, status(() -> forms.delete(ana, GUILD, form.id())));
        assertEquals(1, forms.list(ana, GUILD).size());
        forms.delete(ana, GUILD, form.id());
        assertTrue(forms.list(ana, GUILD).isEmpty());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM guild_form_responses", Integer.class));
    }

    @Test void responsesArePagedAndFiltered() {
        GuildForm form = open();
        for (int i = 0; i < 31; i++) answer(form, "r" + i);
        FormResponsePage first = forms.responses(ana, GUILD, form.id(), "PENDING", null);
        assertEquals(30, first.responses().size());
        FormResponsePage last = forms.responses(ana, GUILD, form.id(), "PENDING", first.next());
        assertEquals(List.of("r0"), last.responses().getFirst().answers().get("q1"));
        assertNull(last.next());
        assertTrue(forms.responses(ana, GUILD, form.id(), "APPROVED", null).responses().isEmpty());
        assertEquals(31, forms.list(ana, GUILD).getFirst().pendingCount());
    }
}
