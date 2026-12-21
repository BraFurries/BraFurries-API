package com.Brafurries.API.user;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.Brafurries.API.entity.community.Community;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.entity.user.UserCommunityStatus;
import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.Brafurries.API.repository.community.CommunityDiscordRepository;
import com.Brafurries.API.repository.community.CommunityTeamRoleRepository;
import com.Brafurries.API.repository.user.UserCommunityStatusRepository;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Real recomputation SQL against the Database-owned migration chain at an exact
 * reviewed SHA, in a private disposable container with synthetic fixtures only.
 * Eligibility comes from the (mocked) membership resolver, as in production.
 */
@EnabledIfEnvironmentVariable(named = "BRF_TEAM_ROLE_DISCORD_SYNC_JDBC_INTEGRATION", matches = "true")
@Testcontainers
class TeamRoleDiscordSyncMariaDbIntegrationTest {
    private static final int COMMUNITY = 994100;
    private static final int OTHER_COMMUNITY = 994101;
    private static final long GUILD = 994000000000000001L;
    private static final long OTHER_GUILD = 994000000000000002L;
    private static final int STAFF = 994200;
    private static final int MOD = 994201;
    private static final int OTHER_ROLE = 994202;
    private static final long STAFF_DISCORD = 994300000000000001L;
    private static final long MOD_DISCORD = 994300000000000002L;
    private static final int ALICE = 994001;
    private static final int BOB = 994002;
    private static final long ALICE_MAIN = 994400000000000001L;
    private static final long ALICE_ALT = 994400000000000002L;
    private static final long BOB_ACCOUNT = 994400000000000003L;

    @Container
    static MariaDBContainer<?> database = new MariaDBContainer<>("mariadb:10.6.28")
        .withDatabaseName("brf_team_discord_disposable")
        .withUsername("brf_team_discord_synthetic")
        .withPassword("brf_team_discord_synthetic_password")
        .withInitScript("team_role_discord_sync_schema.sql");

    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private TeamRoleDiscordSyncService sync;
    private final Set<Integer> ineligible = new HashSet<>();
    private final Set<Integer> legacyApproved = new HashSet<>();

    @BeforeEach
    void resetAndSeed() {
        var datasource = new DriverManagerDataSource(
            database.getJdbcUrl(), database.getUsername(), database.getPassword());
        jdbc = new JdbcTemplate(datasource);
        tx = new TransactionTemplate(new DataSourceTransactionManager(datasource));
        ineligible.clear();
        legacyApproved.clear();

        jdbc.update("DELETE FROM community_team_discord_role_sync WHERE community_id IN (?,?)", COMMUNITY, OTHER_COMMUNITY);
        jdbc.update("DELETE FROM community_team_role_discord_roles WHERE community_id IN (?,?)", COMMUNITY, OTHER_COMMUNITY);
        jdbc.update("DELETE FROM community_team_role_assignments WHERE community_id IN (?,?)", COMMUNITY, OTHER_COMMUNITY);
        jdbc.update("DELETE FROM community_team_roles WHERE community_id IN (?,?)", COMMUNITY, OTHER_COMMUNITY);
        jdbc.update("DELETE FROM user_community_status WHERE community_id IN (?,?)", COMMUNITY, OTHER_COMMUNITY);
        jdbc.update("DELETE FROM community_discord WHERE community_id IN (?,?)", COMMUNITY, OTHER_COMMUNITY);
        jdbc.update("DELETE FROM communities WHERE id IN (?,?)", COMMUNITY, OTHER_COMMUNITY);
        jdbc.update("DELETE FROM user_discord WHERE user_id IN (?,?)", ALICE, BOB);
        jdbc.update("DELETE FROM users WHERE id IN (?,?)", ALICE, BOB);

        jdbc.update("INSERT INTO users(id,username,display_name) VALUES (?,'ci-alice','Alice'),(?,'ci-bob','Bob')",
            ALICE, BOB);
        jdbc.update("INSERT INTO user_discord(user_id,discord_user_id,username) VALUES (?,?,'alice'),(?,?,'alice-alt'),(?,?,'bob')",
            ALICE, ALICE_MAIN, ALICE, ALICE_ALT, BOB, BOB_ACCOUNT);
        jdbc.update("INSERT INTO communities(id,name) VALUES (?,'Synthetic A'),(?,'Synthetic B')",
            COMMUNITY, OTHER_COMMUNITY);
        jdbc.update("INSERT INTO community_discord(community_id,name,guild_id,active) VALUES (?,'a',?,1),(?,'b',?,1)",
            COMMUNITY, GUILD, OTHER_COMMUNITY, OTHER_GUILD);
        jdbc.update("""
            INSERT INTO user_community_status
                (user_id,community_id,member_since,is_present,approved,banned,approval_required)
            VALUES (?,?,NOW(),1,b'1',b'0',0),(?,?,NOW(),1,b'1',b'0',0),(?,?,NOW(),1,b'1',b'0',0)
            """, ALICE, COMMUNITY, BOB, COMMUNITY, ALICE, OTHER_COMMUNITY);
        jdbc.update("INSERT INTO community_team_roles(id,community_id,name,active) VALUES (?,?,'Staff',1),(?,?,'Mod',1),(?,?,'Outro',1)",
            STAFF, COMMUNITY, MOD, COMMUNITY, OTHER_ROLE, OTHER_COMMUNITY);
        // Staff → @Staff + @Mod; Mod → @Mod. Another Community links the same Discord role ID.
        jdbc.update("""
            INSERT INTO community_team_role_discord_roles(community_id,role_id,guild_id,discord_role_id)
            VALUES (?,?,?,?),(?,?,?,?),(?,?,?,?),(?,?,?,?)
            """, COMMUNITY, STAFF, GUILD, STAFF_DISCORD, COMMUNITY, STAFF, GUILD, MOD_DISCORD,
            COMMUNITY, MOD, GUILD, MOD_DISCORD, OTHER_COMMUNITY, OTHER_ROLE, OTHER_GUILD, STAFF_DISCORD);

        UserCommunityStatusRepository memberships = mock(UserCommunityStatusRepository.class);
        when(memberships.findAllByCommunityIdAndUserIdIn(anyInt(), anyCollection())).thenAnswer(call -> {
            int communityId = call.getArgument(0);
            Collection<Integer> users = call.getArgument(1);
            List<UserCommunityStatus> rows = new ArrayList<>();
            for (Integer userId : users) {
                UserCommunityStatus status = membership(communityId, userId);
                if (legacyApproved.contains(userId)) {
                    status.setIsPresent(true);
                    status.setBanned(false);
                    status.setApproved(true);
                }
                rows.add(status);
            }
            return rows;
        });
        CommunityAuthorizationService authorization = mock(CommunityAuthorizationService.class);
        when(authorization.isAuthorizationEligibleMembership(any(UserCommunityStatus.class)))
            .thenAnswer(call -> !ineligible.contains(((UserCommunityStatus) call.getArgument(0)).getUser().getId()));

        sync = new TeamRoleDiscordSyncService(jdbc, mock(CommunityTeamRoleRepository.class),
            mock(CommunityDiscordRepository.class), memberships, authorization,
            mock(GuildManagementAccessService.class), mock(CoddyGuildManagementClient.class),
            mock(CommunityAuditLogRepository.class));
    }

    private static UserCommunityStatus membership(int communityId, int userId) {
        User user = new User();
        user.setId(userId);
        Community community = new Community();
        community.setId(communityId);
        UserCommunityStatus status = new UserCommunityStatus();
        status.setUser(user);
        status.setCommunity(community);
        return status;
    }

    private void assign(int role, int user) {
        jdbc.update("INSERT INTO community_team_role_assignments(community_id,role_id,user_id) VALUES (?,?,?)",
            COMMUNITY, role, user);
    }

    private void unassign(int role, int user) {
        jdbc.update("DELETE FROM community_team_role_assignments WHERE community_id=? AND role_id=? AND user_id=?",
            COMMUNITY, role, user);
    }

    private void recompute(int... users) {
        List<Integer> ids = new ArrayList<>();
        for (int user : users) ids.add(user);
        tx.executeWithoutResult(status -> sync.recomputeUsers(COMMUNITY, ids));
    }

    /** discordUserId:discordRoleId → desired, for one Community. */
    private Map<String, Boolean> state(int communityId) {
        Map<String, Boolean> result = new java.util.TreeMap<>();
        jdbc.query("SELECT discord_user_id,discord_role_id,desired FROM community_team_discord_role_sync WHERE community_id=?",
            rs -> { result.put(rs.getLong(1) + ":" + rs.getLong(2), rs.getBoolean(3)); }, communityId);
        return result;
    }

    private String key(long account, long role) {
        return account + ":" + role;
    }

    @Test
    void assignmentCreatesPendingRowsForTheMembersOwnAccountOnly() {
        assign(STAFF, BOB);
        recompute(BOB);

        assertEquals(Map.of(key(BOB_ACCOUNT, STAFF_DISCORD), true, key(BOB_ACCOUNT, MOD_DISCORD), true),
            state(COMMUNITY));
        assertEquals(2, jdbc.queryForObject("""
            SELECT COUNT(*) FROM community_team_discord_role_sync
            WHERE community_id=? AND sync_status='PENDING' AND user_id=?""", Integer.class, COMMUNITY, BOB));
        assertTrue(state(OTHER_COMMUNITY).isEmpty(), "never writes into another Community");

        long version = jdbc.queryForObject("SELECT MAX(version) FROM community_team_discord_role_sync WHERE community_id=?",
            Long.class, COMMUNITY);
        recompute(BOB);
        assertEquals(version, jdbc.queryForObject("SELECT MAX(version) FROM community_team_discord_role_sync WHERE community_id=?",
            Long.class, COMMUNITY), "idempotent: unchanged state writes nothing");
    }

    @Test
    void removalKeepsDiscordRoleStillRequiredByAnotherInternalRole() {
        assign(STAFF, BOB);
        assign(MOD, BOB);
        recompute(BOB);
        unassign(STAFF, BOB);
        recompute(BOB);

        assertEquals(Map.of(key(BOB_ACCOUNT, STAFF_DISCORD), false, key(BOB_ACCOUNT, MOD_DISCORD), true),
            state(COMMUNITY));
    }

    @Test
    void ineligibleMemberLosesRolesAndRegainsThemOnReturn() {
        assign(MOD, BOB);
        recompute(BOB);
        ineligible.add(BOB);
        recompute(BOB);
        assertEquals(Map.of(key(BOB_ACCOUNT, MOD_DISCORD), false), state(COMMUNITY));

        ineligible.clear();
        recompute(BOB);
        assertEquals(Map.of(key(BOB_ACCOUNT, MOD_DISCORD), true), state(COMMUNITY));
        assertEquals("PENDING", jdbc.queryForObject(
            "SELECT sync_status FROM community_team_discord_role_sync WHERE community_id=?", String.class, COMMUNITY));
    }

    @Test
    void inactiveRoleGrantsNothing() {
        assign(MOD, BOB);
        recompute(BOB);
        jdbc.update("UPDATE community_team_roles SET active=0 WHERE id=?", MOD);
        recompute(BOB);

        assertEquals(Map.of(key(BOB_ACCOUNT, MOD_DISCORD), false), state(COMMUNITY));
    }

    @Test
    void severalDiscordAccountsOnOneUserGetNothingUntilResolved() {
        assign(MOD, ALICE);
        recompute(ALICE);
        assertTrue(state(COMMUNITY).isEmpty(), "ambiguous accounts never receive a role");

        jdbc.update("DELETE FROM user_discord WHERE discord_user_id=?", ALICE_ALT);
        recompute(ALICE);
        assertEquals(Map.of(key(ALICE_MAIN, MOD_DISCORD), true), state(COMMUNITY));
    }

    @Test
    void unlinkedDiscordAccountLosesRole() {
        assign(MOD, BOB);
        recompute(BOB);
        jdbc.update("DELETE FROM user_discord WHERE discord_user_id=?", BOB_ACCOUNT);
        recompute(BOB);

        assertEquals(Map.of(key(BOB_ACCOUNT, MOD_DISCORD), false), state(COMMUNITY));
    }

    @Test
    void sweepFindsAssigneesAndOwnersOfDesiredRows() {
        assign(MOD, BOB);
        recompute(BOB);

        assertEquals(List.of(BOB), sync.sweepUsers(COMMUNITY));
        assertTrue(sync.communitiesWithLinks().containsAll(List.of(COMMUNITY, OTHER_COMMUNITY)));
    }

    @Test
    void legacyApprovedMemberWithUnknownApplicabilityFollowsThePlatformRule() {
        assign(MOD, BOB);
        ineligible.add(BOB); // strict resolver: approval_required NULL with Portaria on
        recompute(BOB);
        assertTrue(state(COMMUNITY).isEmpty());

        legacyApproved.add(BOB); // present, not banned, approved=1
        recompute(BOB);
        assertEquals(Map.of(key(BOB_ACCOUNT, MOD_DISCORD), true), state(COMMUNITY));
    }
}
