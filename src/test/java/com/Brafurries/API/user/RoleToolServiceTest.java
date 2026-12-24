package com.Brafurries.API.user;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.Brafurries.API.entity.community.Community;
import com.Brafurries.API.entity.community.CommunityDiscord;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.repository.community.CommunityDiscordRepository;
import com.Brafurries.API.repository.user.UserRepository;
import com.Brafurries.API.user.GuildManagementAccessService.AuthorizedGuild;
import com.Brafurries.API.user.dto.GuildManagementDtos.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.server.ResponseStatusException;

class RoleToolServiceTest {
    private static final String GUILD = "123456789012345678";
    private final GuildManagementAccessService access = mock(GuildManagementAccessService.class);
    private final CommunityDiscordRepository links = mock(CommunityDiscordRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final CoddyGuildManagementClient coddy = mock(CoddyGuildManagementClient.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final Authentication actor = mock(Authentication.class);
    private final RoleToolService service = new RoleToolService(
        access, links, users, coddy, jdbc,
        mock(PlatformTransactionManager.class), new ObjectMapper()
    );

    @BeforeEach void setup() {
        when(actor.getName()).thenReturn("ADMIN@Example.org");
        GuildResources resources = new GuildResources(GUILD,
            List.of(new GuildRole("900000000000000001", "Membro", 2, false, true),
                    new GuildRole("900000000000000002", "Staff", 12, false, false),
                    new GuildRole("900000000000000003", "Ex-membro", 3, false, true)),
            List.of(new GuildChannel("800000000000000001", "logs", "text", null)),
            List.of(),
            new BotCapabilities(true, true, true, List.of()));
        when(access.authorize(actor, GUILD)).thenReturn(new AuthorizedGuild(77L, resources));
        Community community = mock(Community.class);
        when(community.getId()).thenReturn(15);
        CommunityDiscord link = mock(CommunityDiscord.class);
        when(link.getActive()).thenReturn(true);
        when(link.getCommunity()).thenReturn(community);
        when(links.findByGuildId(Long.parseLong(GUILD))).thenReturn(Optional.of(link));
        User user = mock(User.class);
        when(user.getId()).thenReturn(5);
        when(users.findByEmail("admin@example.org")).thenReturn(Optional.of(user));
    }

    @Test void refusesForeignOrUnassignableRoleBeforeAnyWrite() {
        var fingerprint = "a".repeat(64);
        ResponseStatusException foreign = assertThrows(ResponseStatusException.class,
            () -> service.bulk(actor, GUILD,
                new RoleToolService.BulkRequest("900000000000000999", fingerprint), "test-foreign"));
        assertEquals(HttpStatus.BAD_REQUEST, foreign.getStatusCode());
        ResponseStatusException protectedRole = assertThrows(ResponseStatusException.class,
            () -> service.bulk(actor, GUILD,
                new RoleToolService.BulkRequest("900000000000000002", fingerprint), "test-staff"));
        assertEquals(HttpStatus.FORBIDDEN, protectedRole.getStatusCode());
        verifyNoInteractions(jdbc, coddy);
    }

    @Test void refusesCrossGuildRecoveryLogChannelAndUnsupportedBot() {
        ResponseStatusException foreign = assertThrows(ResponseStatusException.class,
            () -> service.scan(actor, GUILD,
                new RoleToolService.ScanRequest("800000000000000999", "Dyno"), "test-foreign"));
        assertEquals(HttpStatus.BAD_REQUEST, foreign.getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST,
            assertThrows(ResponseStatusException.class,
                () -> service.scan(actor, GUILD,
                    new RoleToolService.ScanRequest("800000000000000001", "Bogus"),
                    "test-source")).getStatusCode());
        verifyNoInteractions(jdbc, coddy);
    }

    @Test void refusesUnlinkedOrInactiveCommunityEvenForAuthorizedDiscordManager() {
        when(links.findByGuildId(Long.parseLong(GUILD))).thenReturn(Optional.empty());
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
            () -> service.list(actor, GUILD));
        assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode());
        verifyNoInteractions(jdbc, coddy);
    }

    @Test void refusesMissingIdempotencyKeyBeforeWriting() {
        assertEquals(HttpStatus.BAD_REQUEST,
            assertThrows(ResponseStatusException.class,
                () -> service.scan(actor, GUILD,
                    new RoleToolService.ScanRequest("800000000000000001", "Dyno"),
                    "")).getStatusCode());
        verifyNoInteractions(jdbc, coddy);
    }
    @Test void nonAdminGuildManagerCannotListSensitiveRecoveryHistory() {
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN,
            "Administrator required")).when(coddy)
            .requireRoleToolAdministrator(GUILD, 77L);
        ResponseStatusException denied = assertThrows(ResponseStatusException.class,
            () -> service.list(actor, GUILD));
        assertEquals(HttpStatus.FORBIDDEN, denied.getStatusCode());
        verifyNoInteractions(jdbc);
    }

    @Test void nonAdminGuildManagerCannotReadRecoveryOperationById() {
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN,
            "Administrator required")).when(coddy)
            .requireRoleToolAdministrator(GUILD, 77L);
        ResponseStatusException denied = assertThrows(ResponseStatusException.class,
            () -> service.get(actor, GUILD, 88L));
        assertEquals(HttpStatus.FORBIDDEN, denied.getStatusCode());
        verifyNoInteractions(jdbc);
    }

    @Test void migrationRejectsSameOrForeignOrUnassignableRolesBeforePersistence() {
        var fingerprint = "a".repeat(64);
        assertEquals(HttpStatus.BAD_REQUEST,
            assertThrows(ResponseStatusException.class,
                () -> service.migrate(actor, GUILD,
                    new RoleToolService.MigrationRequest(
                        "900000000000000001", "900000000000000001", fingerprint),
                    "same")).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST,
            assertThrows(ResponseStatusException.class,
                () -> service.migrate(actor, GUILD,
                    new RoleToolService.MigrationRequest(
                        "900000000000000999", "900000000000000003", fingerprint),
                    "outside")).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN,
            assertThrows(ResponseStatusException.class,
                () -> service.migrate(actor, GUILD,
                    new RoleToolService.MigrationRequest(
                        "900000000000000001", "900000000000000002", fingerprint),
                    "protected")).getStatusCode());
        verifyNoInteractions(jdbc, coddy);
    }

    private static final String SOURCE = "900000000000000001";
    private static final String STAFF = "900000000000000002";
    private static final String TARGET = "900000000000000003";
    private static final String HASH = "a".repeat(64);

    private HttpStatus cloneStatus(String source, String target, String name) {
        return HttpStatus.valueOf(assertThrows(ResponseStatusException.class,
            () -> service.cloneRole(actor, GUILD,
                new RoleToolService.CloneRequest(source, target, name, HASH), "clone"))
            .getStatusCode().value());
    }

    @Test void cloneNeedsExactlyOneValidDestinationBeforeAnyWrite() {
        assertEquals(HttpStatus.BAD_REQUEST, cloneStatus(SOURCE, null, " "));
        assertEquals(HttpStatus.BAD_REQUEST, cloneStatus(SOURCE, TARGET, "Novo"));
        assertEquals(HttpStatus.BAD_REQUEST, cloneStatus(SOURCE, null, "x".repeat(101)));
        assertEquals(HttpStatus.BAD_REQUEST, cloneStatus(SOURCE, SOURCE, null));
        assertEquals(HttpStatus.BAD_REQUEST, cloneStatus("900000000000000999", TARGET, null));
        assertEquals(HttpStatus.FORBIDDEN, cloneStatus(SOURCE, STAFF, null));
        verifyNoInteractions(jdbc, coddy);
    }

    @Test void clonePreviewAcceptsAnUneditableModelAndRefusesAnotherIdentity() throws Exception {
        var mapper = new ObjectMapper();
        String body = """
            {"guildId":"%s","sourceRoleId":"%s","targetRoleId":%s,"blockers":[],"fingerprint":"%s"}
            """;
        when(coddy.roleClonePreview(GUILD, 77L, STAFF, null))
            .thenReturn(mapper.readTree(body.formatted(GUILD, STAFF, "null", HASH)));
        assertEquals(HASH, service.clonePreview(actor, GUILD, STAFF, "").path("fingerprint").asText());

        when(coddy.roleClonePreview(GUILD, 77L, SOURCE, TARGET))
            .thenReturn(mapper.readTree(body.formatted(GUILD, SOURCE, "null", HASH)));
        assertEquals(HttpStatus.CONFLICT, assertThrows(ResponseStatusException.class,
            () -> service.clonePreview(actor, GUILD, SOURCE, TARGET)).getStatusCode());
    }

    @Test void cloneRefusesStaleOrBlockedPreviewWithoutCreatingTheOperation() throws Exception {
        var mapper = new ObjectMapper();
        String body = """
            {"guildId":"%s","sourceRoleId":"%s","targetRoleId":null,"blockers":%s,"fingerprint":"%s"}
            """;
        when(coddy.roleClonePreview(GUILD, 77L, SOURCE, null))
            .thenReturn(mapper.readTree(body.formatted(GUILD, SOURCE, "[]", "b".repeat(64))))
            .thenReturn(mapper.readTree(body.formatted(GUILD, SOURCE, "[\"ROLE_LIMIT\"]", HASH)));
        assertEquals(HttpStatus.CONFLICT, cloneStatus(SOURCE, null, "Novo"));
        assertEquals(HttpStatus.CONFLICT, cloneStatus(SOURCE, null, "Novo"));
        verify(coddy, never()).dispatchRoleTool(anyString(), anyLong(), anyLong());
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test void migrationPreflightRejectsNonAdministratorBeforeReadingMembers() {
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "Administrator required"))
            .when(coddy).requireRoleToolAdministrator(GUILD, 77L);
        assertEquals(HttpStatus.FORBIDDEN,
            assertThrows(ResponseStatusException.class,
                () -> service.migrationPreview(actor, GUILD,
                    "900000000000000001", "900000000000000003")).getStatusCode());
        verify(coddy, never()).roleMigrationPreview(anyString(), anyLong(), anyString(), anyString());
        verifyNoInteractions(jdbc);
    }

    @Test void migrationPreviewAcceptsOnlyMatchingGuildAndRoleIdentity() throws Exception {
        var mapper = new ObjectMapper();
        var payload = mapper.readTree("""
            {"guildId":"123456789012345678",
             "sourceRoleId":"900000000000000001",
             "targetRoleId":"900000000000000003",
             "sourceMembers":10,
             "fingerprint":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}
            """);
        when(coddy.roleMigrationPreview(GUILD, 77L,
            "900000000000000001", "900000000000000003")).thenReturn(payload);
        var actual = service.migrationPreview(actor, GUILD,
            "900000000000000001", "900000000000000003");
        assertEquals(10, actual.path("sourceMembers").asInt());
        verifyNoInteractions(jdbc);
    }

}
