package com.Brafurries.API.incident;

import static com.Brafurries.API.incident.CoddyIncidentDtos.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.Brafurries.API.entity.community.Community;
import com.Brafurries.API.entity.community.CommunityAuditLog;
import com.Brafurries.API.entity.community.CommunityDiscord;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.Brafurries.API.repository.community.CommunityDiscordRepository;
import com.Brafurries.API.repository.community.CommunityRepository;
import com.Brafurries.API.repository.user.UserRepository;
import com.Brafurries.API.user.GuildManagementAccessService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Incident SQL against baseline + V20261222_007 in a disposable container, synthetic data only. */
@EnabledIfEnvironmentVariable(named = "BRF_INCIDENTS_JDBC_INTEGRATION", matches = "true")
@Testcontainers
class CoddyIncidentMariaDbIntegrationTest {
    private static final long GUILD_A = 880000000000000001L;
    private static final long GUILD_B = 880000000000000002L;
    private static final String FP_EVENTS = "a".repeat(40);
    private static final String FP_BALANCE = "b".repeat(40);

    @Container
    static MariaDBContainer<?> database = new MariaDBContainer<>("mariadb:10.6.28")
        .withDatabaseName("brf_incidents_disposable")
        .withUsername("brf_incidents_synthetic")
        .withPassword("brf_incidents_synthetic_password")
        .withInitScript("incidents_schema.sql");

    private JdbcTemplate jdbc;
    private CommunityAuditLogRepository audits;
    private GuildManagementAccessService access;
    private CoddyIncidentService service;
    private final Authentication auth = mock(Authentication.class);
    private int communityA;
    private int communityB;
    private int admin;

    @BeforeEach
    void setUp() {
        SingleConnectionDataSource dataSource = new SingleConnectionDataSource(
            database.getJdbcUrl(), database.getUsername(), database.getPassword(), true);
        jdbc = new JdbcTemplate(dataSource);
        for (String table : List.of("coddy_command_incidents", "user_community_status", "user_discord",
            "community_discord", "communities", "users")) {
            jdbc.update("DELETE FROM " + table + " WHERE 1=1");
        }
        communityA = community("Comunidade A", GUILD_A);
        communityB = community("Comunidade B", GUILD_B);
        jdbc.update("INSERT INTO users (username, display_name) VALUES ('admin', 'Admin')");
        admin = jdbc.queryForObject("SELECT MAX(id) FROM users", Integer.class);
        member("ana", "Ana na A", 900000000000000001L, communityA);

        incident(1, communityA, GUILD_A, 900000000000000001L, "eventos", FP_EVENTS, "Unknown column (antigo)", 60);
        incident(2, communityA, GUILD_A, 900000000000000001L, "eventos", FP_EVENTS, "Unknown column (novo)", 1);
        incident(3, communityA, GUILD_A, 900000000000000009L, "eventos", FP_EVENTS, "Unknown column", 30);
        incident(4, communityB, GUILD_B, 900000000000000005L, "eventos", FP_EVENTS, "Unknown column", 10);
        incident(5, communityB, GUILD_B, 900000000000000005L, "saldo", FP_BALANCE, "KeyError", 5);

        access = mock(GuildManagementAccessService.class);
        CommunityDiscordRepository links = mock(CommunityDiscordRepository.class);
        when(links.findByGuildId(GUILD_A)).thenReturn(Optional.of(link(communityA, GUILD_A)));
        when(links.findByGuildId(GUILD_B)).thenReturn(Optional.of(link(communityB, GUILD_B)));
        CommunityRepository communities = mock(CommunityRepository.class);
        when(communities.getReferenceById(anyInt())).thenAnswer(call -> {
            Community community = new Community();
            community.setId(call.getArgument(0));
            return community;
        });
        audits = mock(CommunityAuditLogRepository.class);
        User actor = new User();
        actor.setId(admin);
        service = new CoddyIncidentService(jdbc, access, links, communities, audits, mock(UserRepository.class),
            new ObjectMapper(), new DataSourceTransactionManager(dataSource)) {
            @Override
            User actor(Authentication authentication) {
                return actor;
            }
        };
    }

    private int community(String name, long guild) {
        jdbc.update("INSERT INTO communities (name) VALUES (?)", name);
        int id = jdbc.queryForObject("SELECT MAX(id) FROM communities", Integer.class);
        jdbc.update("INSERT INTO community_discord (community_id, guild_id, name, active) VALUES (?, ?, ?, 1)", id, guild, name);
        return id;
    }

    private void member(String username, String communityName, long snowflake, int community) {
        jdbc.update("INSERT INTO users (username, display_name) VALUES (?, ?)", username, username);
        int id = jdbc.queryForObject("SELECT MAX(id) FROM users", Integer.class);
        jdbc.update("INSERT INTO user_discord (user_id, discord_user_id, username, display_name) VALUES (?, ?, ?, ?)",
            id, snowflake, username + "_discord", username);
        jdbc.update("INSERT INTO user_community_status (user_id, community_id, display_name, member_since)"
            + " VALUES (?, ?, ?, UTC_TIMESTAMP())", id, community, communityName);
    }

    private void incident(long invocation, int community, long guild, long user, String command, String fp,
                          String summary, int minutesAgo) {
        jdbc.update("""
            INSERT INTO coddy_command_incidents
              (invocation_kind, invocation_id, community_id, guild_id, discord_user_id, command_name,
               error_type, error_fingerprint, error_summary, occurred_at)
            VALUES ('SLASH', ?, ?, ?, ?, ?, 'ProgrammingError', ?, ?, UTC_TIMESTAMP(6) - INTERVAL ? MINUTE)
            """, 1180000000000000000L + invocation, community, guild, user, command, fp, summary, minutesAgo);
    }

    private static CommunityDiscord link(int communityId, long guild) {
        Community community = new Community();
        community.setId(communityId);
        CommunityDiscord link = new CommunityDiscord();
        link.setCommunity(community);
        link.setGuildId(guild);
        return link;
    }

    private HttpStatus status(Runnable call) {
        ResponseStatusException error = assertThrows(ResponseStatusException.class, call::run);
        return HttpStatus.valueOf(error.getStatusCode().value());
    }

    @Test
    void adminSeesEveryServerGroupedByFailure() {
        List<IncidentGroup> groups = service.adminGroups("OPEN", null).groups();
        assertEquals(List.of(FP_EVENTS, FP_BALANCE), groups.stream().map(IncidentGroup::fingerprint).toList());
        IncidentGroup events = groups.get(0);
        assertEquals(4, events.occurrences());
        assertEquals(3, events.affectedMembers());
        assertEquals(2, events.communities());
        assertEquals("Unknown column (novo)", events.latestSummary());
        assertEquals(IncidentStatus.OPEN, events.status());

        assertEquals(1, service.adminGroups("OPEN", communityB).groups().stream()
            .filter(group -> group.fingerprint().equals(FP_EVENTS)).findFirst().orElseThrow().occurrences());
    }

    @Test
    void communityStaffOnlySeeTheirOwnServer() {
        List<IncidentGroup> groups = service.guildGroups(auth, String.valueOf(GUILD_A), "OPEN").groups();
        assertEquals(1, groups.size());
        assertEquals(3, groups.get(0).occurrences());
        assertEquals(1, groups.get(0).communities());
        verify(access).authorize(auth, String.valueOf(GUILD_A));

        IncidentGroupDetail detail = service.guildGroup(auth, String.valueOf(GUILD_A), FP_EVENTS);
        assertEquals(3, detail.incidents().size());
        assertTrue(detail.incidents().stream().allMatch(incident -> incident.communityId() == communityA));
        Incident newest = detail.incidents().get(0);
        assertEquals("C-000002", newest.reference());
        assertEquals("Ana na A", newest.memberName());
        assertEquals("ana_discord", newest.memberUsername());

        // B's balance failure is not visible from A, not even by fingerprint.
        assertEquals(HttpStatus.NOT_FOUND, status(() -> service.guildGroup(auth, String.valueOf(GUILD_A), FP_BALANCE)));
    }

    @Test
    void resolvingThenNotifyingOnlyTouchesResolvedRowsOnce() {
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY,
            status(() -> service.requestNotification(auth, FP_EVENTS, new NotifyRequest("Corrigimos o /eventos!"))));

        assertEquals(4, service.setStatus(auth, FP_EVENTS, new StatusRequest(IncidentStatus.RESOLVED, "deploy 22/12")).incidents());
        ArgumentCaptor<CommunityAuditLog> audit = ArgumentCaptor.forClass(CommunityAuditLog.class);
        verify(audits, times(2)).save(audit.capture());
        assertTrue(audit.getAllValues().stream().allMatch(log -> log.getAction().equals("COMMAND_INCIDENTS_STATUS_CHANGED")));

        // A new failure after the fix opens the group again (regression).
        incident(6, communityA, GUILD_A, 900000000000000001L, "eventos", FP_EVENTS, "Unknown column", 0);
        assertEquals(IncidentStatus.OPEN, service.adminGroup(FP_EVENTS).group().status());

        ActionResult notified = service.requestNotification(auth, FP_EVENTS, new NotifyRequest("Corrigimos o /eventos, pode tentar de novo!"));
        assertEquals(4, notified.incidents());
        assertEquals(3, notified.members());
        assertEquals(1, jdbc.queryForObject(
            "SELECT COUNT(*) FROM coddy_command_incidents WHERE error_fingerprint = ? AND notification_status = 'NOT_REQUESTED'",
            Integer.class, FP_EVENTS));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY,
            status(() -> service.requestNotification(auth, FP_EVENTS, new NotifyRequest("Corrigimos o /eventos de novo!"))));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY,
            status(() -> service.requestNotification(auth, FP_BALANCE, new NotifyRequest("curta"))));
    }

    @Test
    void ignoringAndReopening() {
        service.setStatus(auth, FP_BALANCE, new StatusRequest(IncidentStatus.IGNORED, null));
        assertTrue(service.adminGroups("OPEN", null).groups().stream().noneMatch(g -> g.fingerprint().equals(FP_BALANCE)));
        assertEquals(IncidentStatus.IGNORED, service.adminGroups("IGNORED", null).groups().get(0).status());

        assertEquals(1, service.setStatus(auth, FP_BALANCE, new StatusRequest(IncidentStatus.OPEN, null)).incidents());
        assertEquals(1, jdbc.queryForObject(
            "SELECT COUNT(*) FROM coddy_command_incidents WHERE error_fingerprint = ? AND status = 'OPEN' AND resolved_at IS NULL",
            Integer.class, FP_BALANCE));
        assertEquals(HttpStatus.NOT_FOUND, status(() -> service.adminGroup("not-a-fingerprint")));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(() -> service.adminGroups("WHATEVER", null)));
    }
}
