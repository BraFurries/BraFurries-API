package com.Brafurries.API.platform.invite;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.Brafurries.API.creatorstudio.CreatorStudioAccessService;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.platform.PlatformAuthorizationService;
import com.Brafurries.API.platform.PlatformAuthorizationService.Access;
import com.Brafurries.API.platform.PlatformAuthorizationService.Actor;
import com.Brafurries.API.platform.invite.PlatformAccessInviteService.CreateInvite;
import com.Brafurries.API.platform.invite.PlatformAccessInviteService.CreatorStudioGrant;
import com.Brafurries.API.platform.invite.PlatformAccessInviteService.IssuedInvite;
import com.Brafurries.API.platform.invite.PlatformAccessInviteService.Redemption;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Real invite SQL against the full Database-owned migration chain at an exact
 * reviewed SHA, in a private disposable container with synthetic fixtures only.
 */
@EnabledIfEnvironmentVariable(named = "BRF_PLATFORM_ACCESS_INVITE_JDBC_INTEGRATION", matches = "true")
@Testcontainers
class PlatformAccessInviteMariaDbIntegrationTest {
    private static final int OWNER = 993001;
    private static final int NEWCOMER = 993002;
    private static final int DISCORD_MEMBER = 993003;
    private static final int BANNED = 993004;
    private static final int COMMUNITY = 993100;
    private static final int STAFF_ROLE = 993200;
    private static final int OLD_ROLE = 993201;

    @Container
    static MariaDBContainer<?> database = new MariaDBContainer<>("mariadb:10.6.28")
        .withDatabaseName("brf_invite_disposable")
        .withUsername("brf_invite_synthetic")
        .withPassword("brf_invite_synthetic_password")
        .withInitScript("platform_access_invite_schema.sql");

    private JdbcTemplate jdbc;
    private TransactionTemplate transactions;
    private PlatformAuthorizationService authorization;
    private PlatformAccessInviteService invites;
    private Authentication ownerAuth;

    @BeforeEach
    void resetAndSeed() {
        var datasource = new DriverManagerDataSource(
            database.getJdbcUrl(), database.getUsername(), database.getPassword());
        jdbc = new JdbcTemplate(datasource);
        transactions = new TransactionTemplate(new DataSourceTransactionManager(datasource));

        jdbc.update("DELETE FROM platform_access_invite_roles");
        jdbc.update("DELETE FROM platform_access_invite_permissions");
        jdbc.update("DELETE FROM platform_access_invites");
        jdbc.update("DELETE FROM creator_studio_subscription_events");
        jdbc.update("DELETE FROM creator_studio_subscriptions");
        jdbc.update("DELETE FROM platform_access_audit");
        jdbc.update("DELETE FROM platform_role_permissions WHERE role_id IN (?,?)", STAFF_ROLE, OLD_ROLE);
        jdbc.update("DELETE FROM platform_user_permissions");
        jdbc.update("DELETE FROM platform_authorized_users");
        jdbc.update("DELETE FROM community_audit_log WHERE community_id=?", COMMUNITY);
        jdbc.update("DELETE FROM community_team_role_assignments WHERE community_id=?", COMMUNITY);
        jdbc.update("DELETE FROM community_team_roles WHERE community_id=?", COMMUNITY);
        jdbc.update("DELETE FROM user_community_status WHERE community_id=?", COMMUNITY);
        jdbc.update("DELETE FROM communities WHERE id=?", COMMUNITY);
        jdbc.update("DELETE FROM users WHERE id BETWEEN 993001 AND 993004");
        jdbc.update("""
            INSERT INTO users(id,username,display_name,email,email_verified_at) VALUES
              (993001,'ci-owner','Owner','owner@example.invalid',UTC_TIMESTAMP(6)),
              (993002,'ci-newcomer','Telegram staff','new@example.invalid',UTC_TIMESTAMP(6)),
              (993003,'ci-discord','Discord member','discord@example.invalid',UTC_TIMESTAMP(6)),
              (993004,'ci-banned','Banned','banned@example.invalid',UTC_TIMESTAMP(6))
            """);
        jdbc.update("INSERT INTO communities(id,name) VALUES (?,'Synthetic BraFurries')", COMMUNITY);
        jdbc.update("INSERT INTO community_team_roles(id,community_id,name,active) VALUES (?,?,'Staff meet',1)",
            STAFF_ROLE, COMMUNITY);
        jdbc.update("INSERT INTO community_team_roles(id,community_id,name,active) VALUES (?,?,'Old',0)",
            OLD_ROLE, COMMUNITY);
        jdbc.update("""
            INSERT INTO user_community_status
                (user_id,community_id,member_since,is_present,approved,banned,approval_required)
            VALUES (?,?,NOW(),1,b'1',b'0',0),(?,?,NOW(),1,b'0',b'1',0)
            """, DISCORD_MEMBER, COMMUNITY, BANNED, COMMUNITY);
        // Team grant so the personal permission can become effective.
        jdbc.update("""
            INSERT INTO platform_role_permissions(role_id,permission_code,granted_by_user_id)
            VALUES (?,'PARTNERS_MANAGE',?)
            ON DUPLICATE KEY UPDATE granted_by_user_id=granted_by_user_id
            """, STAFF_ROLE, OWNER);

        authorization = mock(PlatformAuthorizationService.class);
        when(authorization.officialCommunityId()).thenReturn(COMMUNITY);
        ownerAuth = auth(OWNER);
        when(authorization.requireOwner(ownerAuth)).thenReturn(user(OWNER));
        when(authorization.resolveUserId(OWNER))
            .thenReturn(new Actor(user(OWNER), new Access(true, true, Set.of())));
        invites = new PlatformAccessInviteService(authorization,
            new CreatorStudioAccessService(authorization, jdbc), jdbc);
    }

    private static User user(int id) {
        User user = new User();
        user.setId(id);
        return user;
    }

    private Authentication auth(int id) {
        Authentication authentication = mock(Authentication.class);
        when(authorization.currentUser(authentication)).thenReturn(user(id));
        return authentication;
    }

    private IssuedInvite fullInvite() {
        return invites.create(ownerAuth, new CreateInvite("Staff do meet", null, false,
            List.of("PARTNERS_MANAGE"), List.of(STAFF_ROLE), CreatorStudioGrant.PILOT_PRO));
    }

    private Redemption redeem(int userId, String token) {
        Authentication authentication = auth(userId);
        return transactions.execute(status -> invites.redeem(authentication, token));
    }

    private int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    @Test
    void storesOnlyTheTokenDigestAndExpiresInSevenDaysByDefault() {
        IssuedInvite issued = fullInvite();
        assertTrue(issued.token().matches("[0-9a-f]{64}"));
        assertEquals(0, count("SELECT COUNT(*) FROM platform_access_invites WHERE token_hash=?", issued.token()));
        assertEquals(1, count("SELECT COUNT(*) FROM platform_access_invites WHERE token_hash=?",
            PlatformAccessInviteService.hash(issued.token())));
        assertEquals(7, count("SELECT TIMESTAMPDIFF(DAY,created_at,expires_at) FROM platform_access_invites"));
        // Personal permissions imply platform approval.
        assertTrue(issued.invite().platformApproval());
        assertEquals("ACTIVE", issued.invite().status());
        assertEquals(List.of(STAFF_ROLE), issued.invite().roles().stream().map(r -> r.id()).toList());
    }

    @Test
    void rejectsInvalidPresets() {
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> invites.create(ownerAuth,
            new CreateInvite("x", null, false, List.of(), List.of(), null)));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> invites.create(ownerAuth,
            new CreateInvite("x", null, false, List.of(), List.of(OLD_ROLE), null)));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> invites.create(ownerAuth,
            new CreateInvite("x", null, false, List.of("NOT_A_PERMISSION"), List.of(), null)));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> invites.create(ownerAuth,
            new CreateInvite("x", 91, true, List.of(), List.of(), null)));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> invites.create(ownerAuth,
            new CreateInvite("  ", null, true, List.of(), List.of(), null)));
        assertEquals(0, count("SELECT COUNT(*) FROM platform_access_invites"));
    }

    @Test
    void networklessNewcomerGetsActivePlatformMembershipRoleAndEveryPreset() {
        IssuedInvite issued = fullInvite();
        assertEquals("ACTIVE", invites.preview(issued.token()).status());

        Redemption result = redeem(NEWCOMER, issued.token());

        assertTrue(result.platformApproved());
        assertTrue(result.membershipCreated());
        assertTrue(result.membershipActive());
        assertEquals("GRANTED", result.creatorStudio());
        assertEquals(1, count("""
            SELECT COUNT(*) FROM user_community_status
             WHERE user_id=? AND community_id=? AND is_present=1 AND approval_required=0
               AND banned=0 AND invite_link_used IS NULL AND invited_by IS NULL
            """, NEWCOMER, COMMUNITY));
        assertEquals(1, count("SELECT COUNT(*) FROM community_team_role_assignments WHERE user_id=? AND role_id=?",
            NEWCOMER, STAFF_ROLE));
        assertEquals(1, count("SELECT COUNT(*) FROM platform_authorized_users WHERE user_id=? AND approved_by_user_id=?",
            NEWCOMER, OWNER));
        assertEquals(1, count("""
            SELECT COUNT(*) FROM platform_user_permissions
             WHERE user_id=? AND permission_code='PARTNERS_MANAGE' AND granted_by_user_id=?
            """, NEWCOMER, OWNER));
        assertEquals(1, count("""
            SELECT COUNT(*) FROM creator_studio_subscriptions
             WHERE user_id=? AND tier='PRO' AND source_kind='PILOT' AND status='ACTIVE' AND expires_at IS NULL
            """, NEWCOMER));
        assertEquals(1, count("""
            SELECT COUNT(*) FROM community_audit_log
             WHERE community_id=? AND actor_user_id=? AND action='TEAM_MEMBER_ASSIGNED'
            """, COMMUNITY, OWNER));
        assertEquals(2, count("SELECT COUNT(*) FROM platform_access_audit WHERE subject_user_id=?", NEWCOMER));
        assertEquals(1, count("""
            SELECT COUNT(*) FROM platform_access_invites
             WHERE status='REDEEMED' AND redeemed_by_user_id=? AND membership_created=1
            """, NEWCOMER));

        // Same predicate the platform uses to resolve permissions: now effective.
        assertEquals(1, count("""
            SELECT COUNT(DISTINCT personal.permission_code)
              FROM platform_authorized_users approved
              JOIN platform_user_permissions personal ON personal.user_id=approved.user_id
              JOIN platform_role_permissions team_grant ON team_grant.permission_code=personal.permission_code
              JOIN community_team_roles role ON role.id=team_grant.role_id AND role.community_id=? AND role.active=1
              JOIN community_team_role_assignments assignment
                ON assignment.role_id=role.id AND assignment.community_id=role.community_id
               AND assignment.user_id=approved.user_id
              JOIN user_community_status membership
                ON membership.community_id=role.community_id AND membership.user_id=approved.user_id
             WHERE approved.user_id=? AND membership.is_present=1 AND COALESCE(membership.banned,0)=0
               AND (membership.approval_required=0 OR membership.approved=1)
            """, COMMUNITY, NEWCOMER));
    }

    @Test
    void linkIsSingleUse() {
        IssuedInvite issued = fullInvite();
        redeem(NEWCOMER, issued.token());
        assertStatus(HttpStatus.GONE, () -> redeem(DISCORD_MEMBER, issued.token()));
        assertEquals("REDEEMED", invites.preview(issued.token()).status());
        assertEquals(0, count("SELECT COUNT(*) FROM community_team_role_assignments WHERE user_id=?", DISCORD_MEMBER));
    }

    @Test
    void existingMemberKeepsMembershipAndExistingStudioAccessIsNeverOverridden() {
        jdbc.update("""
            INSERT INTO creator_studio_subscriptions
                (user_id,tier,source_kind,status,starts_at,expires_at,issued_by_user_id)
            VALUES (?,'PRO','BILLING','ACTIVE',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6)+INTERVAL 30 DAY,?)
            """, DISCORD_MEMBER, OWNER);
        IssuedInvite issued = invites.create(ownerAuth, new CreateInvite("Discord", 3, false,
            List.of(), List.of(STAFF_ROLE), CreatorStudioGrant.FREE));

        Redemption result = redeem(DISCORD_MEMBER, issued.token());

        assertFalse(result.membershipCreated());
        assertTrue(result.membershipActive());
        assertEquals("KEPT_EXISTING", result.creatorStudio());
        assertEquals(1, count("SELECT COUNT(*) FROM user_community_status WHERE user_id=? AND community_id=?",
            DISCORD_MEMBER, COMMUNITY));
        assertEquals(1, count("SELECT COUNT(*) FROM creator_studio_subscriptions WHERE user_id=? AND source_kind='BILLING'",
            DISCORD_MEMBER));
        assertEquals(0, count("SELECT COUNT(*) FROM platform_authorized_users WHERE user_id=?", DISCORD_MEMBER));
    }

    @Test
    void bannedAccountFailsWithoutAnyPartialGrant() {
        IssuedInvite issued = fullInvite();
        assertStatus(HttpStatus.FORBIDDEN, () -> redeem(BANNED, issued.token()));
        assertEquals(0, count("SELECT COUNT(*) FROM platform_authorized_users WHERE user_id=?", BANNED));
        assertEquals(0, count("SELECT COUNT(*) FROM creator_studio_subscriptions WHERE user_id=?", BANNED));
        assertEquals(0, count("SELECT COUNT(*) FROM community_team_role_assignments WHERE user_id=?", BANNED));
        assertEquals("ACTIVE", invites.preview(issued.token()).status());
    }

    @Test
    void revokedExpiredForeignOrIssuerUseIsRefused() {
        IssuedInvite revoked = fullInvite();
        invites.revoke(ownerAuth, revoked.invite().id());
        assertStatus(HttpStatus.GONE, () -> redeem(NEWCOMER, revoked.token()));

        IssuedInvite expired = fullInvite();
        jdbc.update("UPDATE platform_access_invites SET created_at=created_at-INTERVAL 10 DAY,"
            + "expires_at=UTC_TIMESTAMP(6)-INTERVAL 1 SECOND WHERE id=?", expired.invite().id());
        assertEquals("EXPIRED", invites.preview(expired.token()).status());
        assertStatus(HttpStatus.GONE, () -> redeem(NEWCOMER, expired.token()));

        IssuedInvite own = fullInvite();
        assertStatus(HttpStatus.CONFLICT, () -> redeem(OWNER, own.token()));

        IssuedInvite orphaned = fullInvite();
        when(authorization.resolveUserId(OWNER))
            .thenReturn(new Actor(user(OWNER), new Access(false, true, Set.of())));
        assertStatus(HttpStatus.GONE, () -> redeem(NEWCOMER, orphaned.token()));

        assertStatus(HttpStatus.NOT_FOUND, () -> invites.preview("not-a-token"));
        assertStatus(HttpStatus.NOT_FOUND, () -> invites.preview("0".repeat(64)));
        assertEquals(0, count("SELECT COUNT(*) FROM platform_authorized_users WHERE user_id=?", NEWCOMER));
    }

    @Test
    void renewedLinkReplacesTheOldOneAndListFiltersByEffectiveStatus() {
        IssuedInvite issued = fullInvite();
        IssuedInvite renewed = invites.renewLink(ownerAuth, issued.invite().id());
        assertNotEquals(issued.token(), renewed.token());
        assertStatus(HttpStatus.NOT_FOUND, () -> invites.preview(issued.token()));
        assertEquals("ACTIVE", invites.preview(renewed.token()).status());

        IssuedInvite expired = fullInvite();
        jdbc.update("UPDATE platform_access_invites SET created_at=created_at-INTERVAL 10 DAY,"
            + "expires_at=UTC_TIMESTAMP(6)-INTERVAL 1 SECOND WHERE id=?", expired.invite().id());
        assertEquals(1, invites.list(ownerAuth, "ACTIVE", 1, 25).total());
        assertEquals(1, invites.list(ownerAuth, "EXPIRED", 1, 25).total());
        assertEquals(2, invites.list(ownerAuth, "ALL", 1, 25).total());
        assertStatus(HttpStatus.CONFLICT, () -> invites.renewLink(ownerAuth, expired.invite().id()));
    }

    @Test
    void deletingARoleRemovesItFromPendingInvites() {
        IssuedInvite issued = fullInvite();
        jdbc.update("DELETE FROM platform_role_permissions WHERE role_id=?", STAFF_ROLE);
        jdbc.update("DELETE FROM community_team_roles WHERE id=?", STAFF_ROLE);
        assertEquals(List.of(), invites.preview(issued.token()).roles());
        Redemption result = redeem(NEWCOMER, issued.token());
        assertFalse(result.membershipCreated());
        assertEquals(0, count("SELECT COUNT(*) FROM user_community_status WHERE user_id=?", NEWCOMER));
    }

    private static void assertStatus(HttpStatus expected, Runnable action) {
        ResponseStatusException error = assertThrows(ResponseStatusException.class, action::run);
        assertEquals(expected, error.getStatusCode());
    }
}
