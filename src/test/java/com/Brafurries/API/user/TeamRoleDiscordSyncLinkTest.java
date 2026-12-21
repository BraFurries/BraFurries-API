package com.Brafurries.API.user;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.Brafurries.API.entity.community.Community;
import com.Brafurries.API.entity.community.CommunityDiscord;
import com.Brafurries.API.entity.community.CommunityTeamRole;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.Brafurries.API.repository.community.CommunityDiscordRepository;
import com.Brafurries.API.repository.community.CommunityTeamRoleRepository;
import com.Brafurries.API.repository.user.UserCommunityStatusRepository;
import com.Brafurries.API.user.GuildManagementAccessService.AuthorizedGuild;
import com.Brafurries.API.user.dto.GuildManagementDtos.BotCapabilities;
import com.Brafurries.API.user.dto.GuildManagementDtos.GuildResources;
import com.Brafurries.API.user.dto.GuildManagementDtos.GuildRole;
import com.Brafurries.API.user.dto.TeamRoleDiscordSyncDtos.LinkRequest;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;

/** Who may link which Discord role to an internal role. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TeamRoleDiscordSyncLinkTest {
    @Mock JdbcTemplate jdbc;
    @Mock CommunityTeamRoleRepository roles;
    @Mock CommunityDiscordRepository links;
    @Mock UserCommunityStatusRepository memberships;
    @Mock CommunityAuthorizationService authorization;
    @Mock GuildManagementAccessService guildAccess;
    @Mock CoddyGuildManagementClient coddy;
    @Mock CommunityAuditLogRepository audits;
    @Mock Authentication auth;

    TeamRoleDiscordSyncService service;
    Community community;

    @BeforeEach
    void init() {
        service = new TeamRoleDiscordSyncService(jdbc, roles, links, memberships, authorization,
            guildAccess, coddy, audits);
        community = new Community();
        community.setId(5);
        CommunityTeamRole role = new CommunityTeamRole();
        role.setId(3);
        role.setCommunity(community);
        when(roles.findByIdAndCommunity(3, community)).thenReturn(Optional.of(role));
        CommunityDiscord guild = new CommunityDiscord();
        guild.setCommunity(community);
        guild.setGuildId(555L);
        guild.setActive(true);
        when(links.findByCommunityIds(List.of(5))).thenReturn(List.of(guild));
        when(guildAccess.authorize(auth, "555")).thenReturn(new AuthorizedGuild(42L, new GuildResources("555",
            List.of(
                new GuildRole("900", "Staff", 5, false, true, false, true),
                new GuildRole("901", "Admin", 6, false, true, true, true),
                new GuildRole("902", "Acima de mim", 7, false, true, false, false),
                new GuildRole("903", "Sensibilidade desconhecida", 4, false, true, null, true)),
            List.of(), List.of(), new BotCapabilities(true, true, true, List.of()))));
    }

    private void actor(boolean owner, boolean admin) {
        User user = new User();
        user.setId(7);
        var context = new CommunityAuthorizationService.CommunityAccessContext(
            community, user, owner, admin, true, Set.of(CommunityCapability.TEAM_MANAGE_STRUCTURE),
            List.of(), Map.of(), Set.of());
        when(authorization.requireTeamTarget(auth, 5, CommunityCapability.TEAM_MANAGE_STRUCTURE, 3))
            .thenReturn(context);
    }

    private void verifyInserted(long discordRoleId, int sensitive) {
        verify(jdbc).update(argThat((String sql) -> sql != null && sql.contains("INSERT INTO community_team_role_discord_roles")),
            eq(5), eq(3), eq(555L), eq(discordRoleId), eq(7), eq(sensitive), eq(sensitive), eq(sensitive), eq(7));
    }

    private void verifyNothingInserted() {
        boolean inserted = mockingDetails(jdbc).getInvocations().stream()
            .anyMatch(call -> call.getMethod().getName().equals("update")
                && call.getArguments().length > 0
                && String.valueOf(call.getArguments()[0]).contains("INSERT INTO"));
        assertFalse(inserted, "no link may be written");
    }

    private int status(Runnable call) {
        return assertThrows(ResponseStatusException.class, call::run).getStatusCode().value();
    }

    @Test
    void teamManagerLinksOrdinaryRoleBelowTheirOwn() {
        actor(false, false);
        service.addLink(auth, 5, 3, new LinkRequest("900", null));
        verifyInserted(900L, 0);
        verify(audits).save(any());
    }

    @Test
    void nobodyLinksRoleAtOrAboveTheirTopDiscordRole() {
        actor(true, true);
        assertEquals(403, status(() -> service.addLink(auth, 5, 3, new LinkRequest("902", true))));
        verifyNothingInserted();
    }

    @Test
    void sensitiveRoleRequiresCommunityAdminOrOwner() {
        actor(false, false);
        assertEquals(403, status(() -> service.addLink(auth, 5, 3, new LinkRequest("901", true))));
        verifyNothingInserted();
    }

    @Test
    void sensitiveRoleRequiresExplicitConfirmation() {
        actor(false, true);
        assertEquals(409, status(() -> service.addLink(auth, 5, 3, new LinkRequest("901", null))));
        verifyNothingInserted();
    }

    @Test
    void adminLinksConfirmedSensitiveRoleRecordingTheConfirmation() {
        actor(false, true);
        service.addLink(auth, 5, 3, new LinkRequest("901", true));
        verifyInserted(901L, 1);
    }

    @Test
    void unknownSensitivityIsTreatedAsSensitive() {
        actor(false, false);
        assertEquals(403, status(() -> service.addLink(auth, 5, 3, new LinkRequest("903", true))));
        actor(true, false);
        service.addLink(auth, 5, 3, new LinkRequest("903", true));
        verifyInserted(903L, 1);
    }

    @Test
    void assigningToRoleWithSensitiveLinkRequiresAdminOrOwner() {
        User user = new User();
        user.setId(7);
        var manager = new CommunityAuthorizationService.CommunityAccessContext(
            community, user, false, false, true, Set.of(), List.of(), Map.of(), Set.of());
        when(jdbc.queryForObject(contains("is_sensitive=1"), eq(Integer.class), eq(5), eq(3))).thenReturn(1);
        assertEquals(403, status(() -> service.requireSensitiveAuthority(manager, 3)));

        var admin = new CommunityAuthorizationService.CommunityAccessContext(
            community, user, false, true, true, Set.of(), List.of(), Map.of(), Set.of());
        assertDoesNotThrow(() -> service.requireSensitiveAuthority(admin, 3));

        when(jdbc.queryForObject(contains("is_sensitive=1"), eq(Integer.class), eq(5), eq(3))).thenReturn(0);
        assertDoesNotThrow(() -> service.requireSensitiveAuthority(manager, 3));
    }
}
