package com.Brafurries.API.user;

import static org.junit.jupiter.api.Assertions.*;

import com.Brafurries.API.entity.community.Community;
import com.Brafurries.API.entity.community.CommunityDiscord;
import com.Brafurries.API.entity.community.CommunityNetworkMemberStatus;
import com.Brafurries.API.admin.AdminCoddyReachService;
import com.Brafurries.API.repository.community.CommunityNetworkMemberStatusRepository;
import com.Brafurries.API.admin.AdminCoddyPresenceService;
import com.Brafurries.API.repository.community.CommunityDiscordRepository;
import com.Brafurries.API.entity.community.CommunityStore;
import com.Brafurries.API.auth.social.SparseAccountConsolidationExecutor;
import com.Brafurries.API.entity.event.Event;
import com.Brafurries.API.event.EventLogoStorageService;
import com.Brafurries.API.event.EventManagementService;
import com.Brafurries.API.event.EventPartnerManagementService;
import com.Brafurries.API.auth.social.SparseAccountOwnershipGuard;
import com.Brafurries.API.auth.social.UserAccountReconciliationPreflightService;
import com.Brafurries.API.auth.social.UserAccountConsolidationPlanner;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.entity.user.UserDiscord;
import com.Brafurries.API.entity.user.UserDiscordLinkChallenge;
import com.Brafurries.API.entity.user.UserSocialIdentity;
import com.Brafurries.API.entity.user.UserRefreshToken;
import com.Brafurries.API.repository.user.UserRefreshTokenRepository;
import com.Brafurries.API.entity.user.UserCommunityStatus;
import com.Brafurries.API.repository.user.UserRepository;
import com.Brafurries.API.repository.user.UserDiscordRepository;
import com.Brafurries.API.repository.user.UserSocialIdentityRepository;
import com.Brafurries.API.repository.user.UserAccountConsolidationRepository;
import com.Brafurries.API.repository.user.UserCommunityStatusRepository;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.time.LocalDateTime;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import com.Brafurries.API.repository.community.CommunityStoreRepository;
import com.Brafurries.API.repository.community.CommunityRepository;
import java.util.List;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Opt-in JPA and control-plane JDBC contracts against the exact schema owned by
 * BraFurries-Database. The baseline is copied into test resources by the
 * disposable GitHub Actions integration job and NEVER checked into API.
 * All SQL writes below create test data only inside Testcontainers.
 */
@EnabledIfEnvironmentVariable(named = "BRF_BASELINE_JPA_INTEGRATION", matches = "true")
@Testcontainers
@DataJpaTest
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.open-in-view=false"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({EventManagementService.class, ThemeControlPlaneStore.class, BackupControlPlaneStore.class,
    SparseAccountConsolidationExecutor.class, SparseAccountOwnershipGuard.class,
    AdminCoddyPresenceService.class, AdminCoddyReachService.class,
    UserAccountReconciliationPreflightService.class, UserAccountConsolidationPlanner.class})
class BaselineSchemaJpaMariaDbIntegrationTest {
    private static final long GUILD_A = 991001L;
    private static final long GUILD_B = 991002L;

    @Container
    @ServiceConnection
    static MariaDBContainer<?> database = new MariaDBContainer<>("mariadb:10.6.28")
        .withDatabaseName("brf_disposable_baseline_compat")
        .withUsername("brf_synthetic_test")
        .withPassword("brf_synthetic_test_only")
        .withInitScript("brafurries_schema_baseline.sql");

    @Autowired private JdbcTemplate jdbc;
    @Autowired private AdminCoddyPresenceService coddyPresence;
    @Autowired private AdminCoddyReachService coddyReach;
    @Autowired private CommunityNetworkMemberStatusRepository networkMembers;
    @Autowired private CommunityDiscordRepository guilds;
    @Autowired private CommunityRepository communities;
    @Autowired private CommunityStoreRepository communityStore;
    @Autowired private EntityManager entityManager;
    @Autowired private ThemeControlPlaneStore themes;
    @Autowired private BackupControlPlaneStore backups;
    @Autowired private UserRepository users;
    @Autowired private UserDiscordRepository discords;
    @Autowired private UserSocialIdentityRepository socialIdentities;
    @Autowired private UserRefreshTokenRepository refreshTokens;
    @Autowired private UserAccountConsolidationRepository consolidationAudit;
    @Autowired private UserCommunityStatusRepository memberships;
    @Autowired private SparseAccountConsolidationExecutor sparseMerge;
    @Autowired private UserAccountReconciliationPreflightService preflight;
    @Autowired private UserAccountConsolidationPlanner planner;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private EventManagementService eventManagement;
    @MockitoBean private EventPartnerManagementService eventPartners;
    @MockitoBean private EventLogoStorageService eventLogos;

    @Test
    void validatesEntityMappingsAgainstDatabaseOwnedSchema() {
        Integer count = jdbc.queryForObject(
            "SELECT COUNT(*) FROM information_schema.TABLES " +
            "WHERE TABLE_SCHEMA=DATABASE() AND TABLE_TYPE='BASE TABLE'",
            Integer.class
        );
        assertEquals(114, count);

        assertEquals(1, jdbc.queryForObject(
            "SELECT COUNT(*) FROM information_schema.COLUMNS " +
            "WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='users' " +
            "AND COLUMN_NAME='email_verified_at' AND IS_NULLABLE='YES'", Integer.class));
        Community community = new Community();
        community.setName("Synthetic tenant");
        community = communities.saveAndFlush(community);
        assertNotNull(community.getId());
        assertEquals("Synthetic tenant", communities.findById(community.getId()).orElseThrow().getName());
    }

    /** The controller maps the edited event after the service transaction has ended. */
    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void eventEditedWithTypeAndDatesKeepsItsHostReadableAfterTheTransaction() {
        jdbc.update("INSERT INTO users (id, username, display_name) VALUES (990801, 'synthetic_host', 'Synthetic Host')");
        jdbc.update("INSERT INTO locale (id, locale_abbrev, locale_name) VALUES (990801, 'ZZ', 'Synthetic State')");
        jdbc.update("INSERT INTO events (id, host_user_id, locale_id, event_name, city, address, price, approved) "
            + "VALUES (990801, 990801, 990801, 'Synthetic Event', 'City', 'Street', 0, 1)");
        jdbc.update("INSERT INTO event_scheduling "
            + "(event_id, starting_datetime, ending_datetime, gcalendar_id, gcal_event_id) "
            + "VALUES (990801, '2099-01-10 10:00:00', '2099-01-10 18:00:00', 'synthetic', 'synthetic-990801')");
        try {
            Event edited = eventManagement.editEvent(990801, JsonNodeFactory.instance.objectNode()
                .put("description", "Edited")
                .put("isEvent", false)
                .put("startingDatetime", "2099-02-10T10:00")
                .put("endingDatetime", "2099-02-10T18:00"));

            assertEquals("Synthetic Host", edited.getHostUser().getDisplayName());
            assertEquals("ZZ", edited.getLocale().getLocaleAbbrev());
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM event_scheduling "
                + "WHERE event_id=990801 AND starting_datetime='2099-02-10 10:00:00'", Integer.class));
        } finally {
            jdbc.update("DELETE FROM event_scheduling WHERE event_id=990801");
            jdbc.update("DELETE FROM events WHERE id=990801");
            jdbc.update("DELETE FROM locale WHERE id=990801");
            jdbc.update("DELETE FROM users WHERE id=990801");
        }
    }

    @Test
    void coddyPresencePagesAndFiltersRealMariaDbByGuildAndTenant() {
        Community north = new Community();
        north.setName("Synthetic North Tenant");
        north = communities.saveAndFlush(north);

        Community south = new Community();
        south.setName("Synthetic South Tenant");
        south = communities.saveAndFlush(south);

        CommunityDiscord northGuild = new CommunityDiscord();
        northGuild.setCommunity(north);
        northGuild.setName("Lobo Demo");
        northGuild.setGuildId(123456789012345678L);
        northGuild.setActive(true);
        northGuild.setUsersQuantity(800);
        northGuild.setMembershipSyncState("HEALTHY");
        northGuild.setLastBotJoinedAt(LocalDateTime.of(2026, 11, 10, 8, 0));
        northGuild.setLastBotLeftAt(LocalDateTime.of(2026, 11, 1, 8, 0));
        guilds.saveAndFlush(northGuild);

        CommunityDiscord southGuild = new CommunityDiscord();
        southGuild.setCommunity(south);
        southGuild.setName("Gato Demo");
        southGuild.setGuildId(223456789012345678L);
        southGuild.setActive(false);
        southGuild.setUsersQuantity(300);
        southGuild.setMembershipSyncState("RECONCILIATION_REQUIRED");
        southGuild.setLastBotJoinedAt(LocalDateTime.of(2026, 12, 1, 8, 0)); // Later than the active one.
        guilds.saveAndFlush(southGuild);
        entityManager.clear();

        // One-to-one community fetch, count query and deterministic pagination
        // are all exercised on MariaDB with the Database-owned schema.
        var first = coddyPresence.list(1, 1, "", "all", null, null, null);
        assertEquals(2, first.pagination().totalItems());
        assertEquals(2, first.pagination().totalPages());
        assertEquals("123456789012345678", first.items().getFirst().guildId());
        assertEquals(1, first.items().size());

        var byGuildId = coddyPresence.list(1, 20, "123456789012345678", "active", null, null, null);
        assertEquals(1, byGuildId.pagination().totalItems());
        assertEquals(north.getId(), byGuildId.items().getFirst().communityId());

        var byTenantName = coddyPresence.list(1, 20, "South Tenant", "all", null, null, null);
        assertEquals(1, byTenantName.pagination().totalItems());
        assertEquals(south.getId(), byTenantName.items().getFirst().communityId());

        var scoped = coddyPresence.list(1, 20, "", "inactive", north.getId(), null, null);
        assertEquals(0, scoped.pagination().totalItems());
        var other = coddyPresence.list(1, 20, "", "inactive", south.getId(), null, null);
        assertEquals(1, other.pagination().totalItems());

        // By entry, the active North comes before the inactive South, which joined later.
        // South never left, so it stays last when ordering by exit either way.
        String lobo = "123456789012345678";
        String gato = "223456789012345678";
        for (String[] order : new String[][] {
            {null, null, lobo}, {"joined", "asc", lobo}, {"joined", "desc", lobo}, {"name", "asc", gato}, {"name", "desc", lobo},
            {"members", "asc", gato}, {"members", "desc", lobo}, {"status", "asc", gato}, {"status", "desc", lobo},
            {"left", "asc", lobo}, {"left", "desc", lobo}}) {
            var ordered = coddyPresence.list(1, 1, "", "all", null, order[0], order[1]);
            assertEquals(order[2], ordered.items().getFirst().guildId(), order[0] + " " + order[1]);
            assertEquals(2, ordered.pagination().totalItems());
        }

        // The search term is literal; % must not match arbitrary servers.
        assertEquals(0, coddyPresence.list(1, 20, "%", "all", null, null, null).pagination().totalItems());
    }

    @Test
    void coddyReachDeduplicatesMembersAndExcludesInactiveAndUnreconciledGuildsOnMariaDb() {
        Community first = new Community();
        first.setName("Distinct Guild One");
        first = communities.saveAndFlush(first);
        Community second = new Community();
        second.setName("Distinct Guild Two");
        second = communities.saveAndFlush(second);
        Community inactive = new Community();
        inactive.setName("Distinct Inactive");
        inactive = communities.saveAndFlush(inactive);
        Community unverified = new Community();
        unverified.setName("Distinct Unreconciled");
        unverified = communities.saveAndFlush(unverified);

        long firstId = 123456789012340001L;
        long secondId = 123456789012340002L;
        long inactiveId = 123456789012340003L;
        long unverifiedId = 123456789012340004L;
        LocalDateTime observedAt = LocalDateTime.of(2026, 11, 11, 11, 0);
        for (var fixture : List.of(
            new Object[] {first, firstId, true, "HEALTHY", observedAt},
            new Object[] {second, secondId, true, "HEALTHY", observedAt},
            new Object[] {inactive, inactiveId, false, "HEALTHY", observedAt},
            new Object[] {unverified, unverifiedId, true, "RECONCILIATION_REQUIRED", null}
        )) {
            CommunityDiscord guild = new CommunityDiscord();
            guild.setCommunity((Community) fixture[0]);
            guild.setGuildId((Long) fixture[1]);
            guild.setName(((Community) fixture[0]).getName());
            guild.setActive((Boolean) fixture[2]);
            guild.setUsersQuantity(5000); // Provider count deliberately inflated.
            guild.setMembershipSyncState((String) fixture[3]);
            guild.setLastFullReconciliationAt((LocalDateTime) fixture[4]);
            guilds.saveAndFlush(guild);
        }

        User repeated = users.saveAndFlush(new User());
        User secondUser = users.saveAndFlush(new User());
        User inactiveOnly = users.saveAndFlush(new User());
        User unverifiedOnly = users.saveAndFlush(new User());
        createTrackedPresence(first, firstId, repeated, true);
        createTrackedPresence(first, firstId, secondUser, true);
        createTrackedPresence(second, secondId, repeated, true); // Same person on two guilds.
        createTrackedPresence(second, secondId, secondUser, false);
        createTrackedPresence(inactive, inactiveId, inactiveOnly, true);
        createTrackedPresence(unverified, unverifiedId, unverifiedOnly, true);
        networkMembers.flush();
        entityManager.clear();

        var summary = coddyReach.read();
        assertEquals(2L, summary.uniqueMembers());
        assertEquals(2L, summary.reconciledServers());
        assertEquals(2L, coddyPresence.list(1, 20, "", "active", null, null, null).summary().estimatedReach());
        assertEquals(2L, coddyPresence.list(1, 20, "", "active", null, null, null).summary().reconciledServers());
    }

    private void createTrackedPresence(Community community, long guildId, User user, boolean present) {
        CommunityNetworkMemberStatus record = new CommunityNetworkMemberStatus();
        record.setCommunity(community);
        record.setNetworkType("DISCORD");
        record.setExternalNetworkId(guildId);
        record.setUser(user);
        record.setIsPresent(present);
        record.setLastObservedAt(LocalDateTime.of(2026, 11, 11, 11, 0));
        networkMembers.save(record);
    }

    @Test
    void refreshTokenCompareAndRevokeRejectsDuplicateRotationOnMariaDb() {
        User owner = new User();
        owner.setEmail("refresh-race@example.invalid");
        owner.setDisplayName("Synthetic refresh case");
        owner = users.saveAndFlush(owner);

        UserRefreshToken old = new UserRefreshToken();
        old.setUser(owner);
        old.setToken("synthetic-refresh-race");
        old.setExpiresAt(java.time.Instant.now().plusSeconds(900));
        refreshTokens.saveAndFlush(old);

        assertEquals(1, refreshTokens.revokeActiveToken(
            "synthetic-refresh-race", java.time.Instant.now()));
        assertEquals(0, refreshTokens.revokeActiveToken(
            "synthetic-refresh-race", java.time.Instant.now()));
        // Bulk JPQL updates bypass the first-level JPA cache.
        entityManager.flush();
        entityManager.clear();
        assertNotNull(refreshTokens.findByToken("synthetic-refresh-race")
            .orElseThrow().getRevokedAt());
    }

    @Test
    void oauthLoginCurrentReadSeesDatabaseDisabledFlagDespiteCachedJpaIdentity() {
        User owner = new User();
        owner.setEmail("oauth-locking@example.invalid");
        owner.setDisplayName("Synthetic OAuth lock case");
        owner = users.saveAndFlush(owner);

        UserSocialIdentity identity = new UserSocialIdentity();
        identity.setUser(owner);
        identity.setProvider("google");
        identity.setProviderSubject("synthetic-lock-proof");
        identity.setLoginEnabled(true);
        socialIdentities.saveAndFlush(identity);

        // Simulate an identity loaded earlier in the session, before a
        // security-state update. A fresh locking read must not reuse its
        // cached enabled=true field.
        assertTrue(socialIdentities.findByProviderAndProviderSubject(
            "google", "synthetic-lock-proof").orElseThrow().getLoginEnabled());
        users.findByIdForUpdate(owner.getId()).orElseThrow();
        assertEquals(1, jdbc.update(
            "UPDATE user_social_identities SET login_enabled=0 WHERE provider=? AND provider_subject=?",
            "google", "synthetic-lock-proof"));
        assertFalse(socialIdentities.currentLoginEnabledForUpdate(
            "google", "synthetic-lock-proof").orElseThrow());
    }

    @Test
    void detachedGoogleSubjectCannotAuthorizeFormerOwnerAfterRebind() {
        User previous = new User();
        previous.setEmail("previous@example.invalid");
        previous = users.saveAndFlush(previous);
        User current = new User();
        current.setEmail("current@example.invalid");
        current = users.saveAndFlush(current);
        String subject = "synthetic-detached-owner";
        UserSocialIdentity original = new UserSocialIdentity();
        original.setUser(previous);
        original.setProvider("google");
        original.setProviderSubject(subject);
        original.setLoginEnabled(true);
        socialIdentities.saveAndFlush(original);
        Long originalId = original.getId();
        assertTrue(socialIdentities.currentGoogleLoginEnabledForOwner(subject, previous.getId()).orElseThrow());
        original.setLoginEnabled(false);
        original.setUnlinkedProviderSubject(subject);
        original.setProviderSubject(null);
        original.setUnlinkedAt(LocalDateTime.now());
        socialIdentities.saveAndFlush(original);
        assertTrue(socialIdentities.currentGoogleLoginEnabledForOwner(subject, previous.getId()).isEmpty());
        UserSocialIdentity replacement = new UserSocialIdentity();
        replacement.setUser(current);
        replacement.setProvider("google");
        replacement.setProviderSubject(subject);
        replacement.setLoginEnabled(true);
        socialIdentities.saveAndFlush(replacement);
        assertTrue(socialIdentities.currentGoogleLoginEnabledForOwner(subject, previous.getId()).isEmpty());
        assertTrue(socialIdentities.currentGoogleLoginEnabledForOwner(subject, current.getId()).orElseThrow());
        assertEquals(List.of(originalId), socialIdentities.archivedGoogleIdentitiesForUpdate(previous.getId()));
        assertEquals(current.getId(), socialIdentities.findByProviderAndProviderSubject("google", subject).orElseThrow().getUser().getId());
    }

    @Test
    void retainsPhysicalCharAndIntegerColumnTypesAfterJpaMappingCorrections() {
        // Verify physical schema remains unchanged: mapping fixes belong in API only.
        String nameType = jdbc.queryForObject(
            "SELECT COLUMN_TYPE FROM information_schema.COLUMNS " +
            "WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='community_store' " +
            "AND COLUMN_NAME='item_name'",
            String.class
        );
        String scheduleIdType = jdbc.queryForObject(
            "SELECT COLUMN_TYPE FROM information_schema.COLUMNS " +
            "WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='event_scheduling' " +
            "AND COLUMN_NAME='id'",
            String.class
        );
        String roleColorType = jdbc.queryForObject(
            "SELECT COLUMN_TYPE FROM information_schema.COLUMNS " +
            "WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='user_custom_roles' " +
            "AND COLUMN_NAME='color'",
            String.class
        );
        assertEquals("char(50)", nameType);
        assertEquals("int(11)", scheduleIdType);
        assertEquals("char(32)", roleColorType);
    }

    @Test
    void roundTripsLegacyCharStoreItemWithoutDatabaseAlteration() {
        Community community = new Community();
        community.setName("CHAR compatibility synthetic tenant");
        community = communities.saveAndFlush(community);

        CommunityStore item = new CommunityStore();
        item.setCommunity(community);
        item.setItemName("Community badge");
        item.setItemPrice(50);
        item.setAllowMultiple(false);
        item.setIsService(false);
        Integer itemId = communityStore.saveAndFlush(item).getId();
        entityManager.clear();

        CommunityStore restored = communityStore.findById(itemId).orElseThrow();
        assertEquals("Community badge", restored.getItemName());
        assertEquals(community.getId(), restored.getCommunity().getId());
    }

    @Test
    void themeStoreNeverExposesOrUpdatesAnotherGuildTheme() {
        long own = themes.createTheme(
            GUILD_A, "Autumn", "Synthetic", 7001L, null,
            "UNCHANGED", "UNCHANGED",
            List.of(new ThemeControlPlaneStore.ResourceWrite("ROLE", 101L, "Autumn role"))
        );
        long foreign = themes.createTheme(
            GUILD_B, "Winter", "Synthetic", 7002L, null,
            "UNCHANGED", "UNCHANGED",
            List.of(new ThemeControlPlaneStore.ResourceWrite("ROLE", 202L, "Winter role"))
        );

        assertNotNull(themes.findTheme(GUILD_A, own));
        assertNull(themes.findTheme(GUILD_A, foreign));
        assertNull(themes.findThemeIncludingDeleted(GUILD_A, foreign));
        assertEquals(List.of(own), themes.listThemes(GUILD_A).stream().map(t -> t.id()).toList());

        boolean overwritten = themes.updateTheme(
            GUILD_A, foreign, "Hijacked", null, "UNCHANGED", "UNCHANGED", List.of()
        );
        assertFalse(overwritten);
        assertFalse(themes.softDeleteTheme(GUILD_A, foreign));
        assertEquals("Winter", themes.findTheme(GUILD_B, foreign).name());
        assertEquals(1, themes.listResourceChanges(foreign).size());
        assertEquals("Winter role", themes.listResourceChanges(foreign).getFirst().targetName());
    }

    @Test
    void backupStoreRejectsCrossGuildSnapshotIdsAndReadsSettingsPerGuild() {
        jdbc.update(
            "INSERT INTO backup_discord(id,guild_id,backup_type,original_name) VALUES (?,?,?,?)",
            96001, GUILD_A, "normal", "A"
        );
        jdbc.update(
            "INSERT INTO backup_discord(id,guild_id,backup_type,original_name) VALUES (?,?,?,?)",
            96002, GUILD_B, "normal", "B"
        );

        assertNotNull(backups.findBackup(GUILD_A, 96001));
        assertNull(backups.findBackup(GUILD_A, 96002));
        assertEquals(List.of(96001), backups.listBackups(GUILD_A).stream().map(b -> b.id()).toList());
        assertFalse(backups.deleteBackupIfIdle(GUILD_A, 96002));
        assertNotNull(backups.findBackup(GUILD_B, 96002));

        backups.writeSettings(GUILD_A, true, "weekly", 10080);
        assertTrue(backups.readSettings(GUILD_A).periodicEnabled());
        assertFalse(backups.readSettings(GUILD_B).periodicEnabled());
    }
    private record SparseFixture(User website, User legacy, UserDiscordLinkChallenge proof) {}

    private SparseFixture sparseFixture(String suffix, long discordId) {
        return sparseFixture(suffix, discordId, true);
    }

    private SparseFixture sparseFixture(String suffix, long discordId, boolean includeVerifiedGoogle) {
        User website = new User();
        website.setEmail("synthetic-google-" + suffix + "@example.invalid");
        website.setDisplayName(includeVerifiedGoogle ? "Google profile" : "Local profile");
        if (!includeVerifiedGoogle) website.setPasswordHash("local-password-hash");
        website = users.saveAndFlush(website);

        User legacy = new User();
        legacy.setDisplayName("Discord profile");
        legacy = users.saveAndFlush(legacy);

        UserDiscord discord = new UserDiscord();
        discord.setUser(legacy);
        discord.setDiscordUserId(discordId);
        discord.setUsername("legacy_" + suffix);
        discord.setDisplayName("Discord profile");
        discords.saveAndFlush(discord);

        if (includeVerifiedGoogle) {
            UserSocialIdentity google = new UserSocialIdentity();
            google.setUser(website);
            google.setProvider("google");
            google.setProviderSubject("synthetic-google-sub-" + suffix);
            google.setVerifiedEmail(website.getEmail());
            socialIdentities.saveAndFlush(google);
        }

        UserDiscordLinkChallenge proof = new UserDiscordLinkChallenge();
        proof.setRequester(website);
        proof.setDiscordUserId(discordId);
        proof.setStatus("VERIFIED");
        return new SparseFixture(website, legacy, proof);
    }

    @Test
    @Transactional(isolation = Isolation.SERIALIZABLE)
    void sparseMergeUsesRealMariaDbFksAndPreservesDiscordHistory() {
        SparseFixture f = sparseFixture("ok", 992224440001L);
        Integer absorbed = f.website().getId();
        Integer canonical = f.legacy().getId();

        // A Discord Community remains attached to the same original user_id.
        Community community = new Community();
        community.setName("Synthetic continuity");
        community = communities.saveAndFlush(community);
        UserCommunityStatus membership = new UserCommunityStatus();
        membership.setUser(f.legacy());
        membership.setCommunity(community);
        membership.setMemberSince(LocalDateTime.now());
        membership.setApproved(true);
        membership.setIsVip(false);
        membership.setIsPartner(false);
        membership.setBanned(false);
        membership.setBirthdayMentionable(false);
        memberships.saveAndFlush(membership);
        Integer membershipId = membership.getId();

        Integer actualCanonical = sparseMerge.consolidate(f.website(), f.proof());

        assertEquals(canonical, actualCanonical);
        entityManager.flush();
        entityManager.clear();
        User web = users.findById(absorbed).orElseThrow();
        User legacy = users.findById(canonical).orElseThrow();
        assertNull(web.getEmail());
        assertEquals(canonical, web.getMergedIntoUser().getId());
        assertEquals("synthetic-google-ok@example.invalid", legacy.getEmail());
        assertEquals(1L, legacy.getAuthVersion());
        assertEquals(1L, web.getAuthVersion());
        assertEquals(canonical, socialIdentities
            .findByProviderAndProviderSubject("google", "synthetic-google-sub-ok")
            .orElseThrow().getUser().getId());
        assertEquals(canonical, memberships.findById(membershipId)
            .orElseThrow().getUser().getId());
        assertEquals(canonical, discords.findByDiscordUserId(992224440001L)
            .orElseThrow().getUser().getId());
        assertTrue(consolidationAudit.existsByAbsorbedUserId(absorbed));
    }

    @Test
    @Transactional(isolation = Isolation.SERIALIZABLE)
    void localPasswordOnlyAccountMergesWithDiscordHistoryWithoutGoogleSubject() {
        // Simulates a person registered with e-mail/password and separately
        // verified through Discord OAuth, using the same provider e-mail.
        SparseFixture f = sparseFixture("localonly", 992224440004L, false);
        Integer absorbed = f.website().getId();
        Integer canonical = f.legacy().getId();

        assertTrue(socialIdentities.findByUserIdAndProvider(absorbed, "google").isEmpty());

        Integer result = sparseMerge.consolidate(f.website(), f.proof());

        assertEquals(canonical, result);
        entityManager.flush();
        entityManager.clear();
        User oldSite = users.findById(absorbed).orElseThrow();
        User current = users.findById(canonical).orElseThrow();

        assertEquals(canonical, oldSite.getMergedIntoUser().getId());
        assertNull(oldSite.getEmail());
        assertNull(oldSite.getPasswordHash());
        assertEquals("synthetic-google-localonly@example.invalid", current.getEmail());
        assertEquals("local-password-hash", current.getPasswordHash());
        assertEquals(1L, current.getAuthVersion());
        assertEquals(1L, oldSite.getAuthVersion());
        assertTrue(socialIdentities.findByUserIdAndProvider(canonical, "google").isEmpty());
        assertEquals(canonical, discords.findByDiscordUserId(992224440004L)
            .orElseThrow().getUser().getId());
        assertTrue(consolidationAudit.existsByAbsorbedUserId(absorbed));
    }

    @Test
    @Transactional(isolation = Isolation.SERIALIZABLE)
    void existingDiscordCommunityBanAndVipStayOnCanonicalAccountWithoutWebsitePrivilegeCopy() {
        SparseFixture f = sparseFixture("preservedrestrictions", 992224440005L, false);
        Community community = new Community();
        community.setName("Synthetic protected community");
        community = communities.saveAndFlush(community);
        UserCommunityStatus membership = new UserCommunityStatus();
        membership.setUser(f.legacy());
        membership.setCommunity(community);
        membership.setMemberSince(LocalDateTime.now());
        membership.setApproved(true);
        membership.setIsVip(true);
        membership.setIsPartner(false);
        membership.setBanned(true);
        membership.setBirthdayMentionable(false);
        memberships.saveAndFlush(membership);

        var findings = preflight.inspect(f.website(), f.legacy());
        assertEquals("PRECHECK_REQUIRED", findings.status());
        var proposal = planner.propose(findings);
        assertEquals("AUTO_MERGE_CANDIDATE", proposal.status());
        assertEquals("DISCORD_HISTORY_OWNER", proposal.preferredCanonicalAccount());

        Integer mergedId = sparseMerge.consolidate(f.website(), f.proof());
        assertEquals(f.legacy().getId(), mergedId);
        entityManager.flush();
        entityManager.clear();

        UserCommunityStatus retained = memberships.findById(membership.getId()).orElseThrow();
        assertEquals(mergedId, retained.getUser().getId());
        assertTrue(Boolean.TRUE.equals(retained.getIsVip()));
        assertTrue(Boolean.TRUE.equals(retained.getBanned()));
        assertEquals(f.legacy().getId(), users.findById(f.website().getId())
            .orElseThrow().getMergedIntoUser().getId());
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void sparseMergeRollbackRestoresBothAccountsAfterPostWriteFailure() {
        TransactionTemplate seed = new TransactionTemplate(transactionManager);
        SparseFixture f = seed.execute(status -> sparseFixture("rollback", 992224440003L));
        assertNotNull(f);

        TransactionTemplate atomic = new TransactionTemplate(transactionManager);
        atomic.setIsolationLevel(TransactionDefinition.ISOLATION_SERIALIZABLE);
        IllegalStateException failure = assertThrows(IllegalStateException.class, () ->
            atomic.execute(status -> {
                sparseMerge.consolidate(f.website(), f.proof());
                // Simulate a failure after all writes/audit; Spring must roll
                // back the complete transaction rather than partial owners.
                throw new IllegalStateException("synthetic rollback after merge");
            }));
        assertEquals("synthetic rollback after merge", failure.getMessage());

        TransactionTemplate check = new TransactionTemplate(transactionManager);
        check.execute(status -> {
            User website = users.findById(f.website().getId()).orElseThrow();
            User legacy = users.findById(f.legacy().getId()).orElseThrow();
            assertEquals("synthetic-google-rollback@example.invalid", website.getEmail());
            assertNull(website.getMergedIntoUser());
            assertNull(legacy.getEmail());
            assertEquals(0L, website.getAuthVersion());
            assertEquals(0L, legacy.getAuthVersion());
            assertEquals(website.getId(), socialIdentities
                .findByProviderAndProviderSubject("google", "synthetic-google-sub-rollback")
                .orElseThrow().getUser().getId());
            assertFalse(consolidationAudit.existsByAbsorbedUserId(website.getId()));
            return null;
        });
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void localPasswordMergeRollbackPreservesOriginalLoginAndNeverLeaksCredentials() {
        TransactionTemplate seed = new TransactionTemplate(transactionManager);
        SparseFixture f = seed.execute(status ->
            sparseFixture("localrollback", 992224440006L, false));
        assertNotNull(f);

        TransactionTemplate atomic = new TransactionTemplate(transactionManager);
        atomic.setIsolationLevel(TransactionDefinition.ISOLATION_SERIALIZABLE);
        assertThrows(IllegalStateException.class, () ->
            atomic.execute(status -> {
                sparseMerge.consolidate(f.website(), f.proof());
                throw new IllegalStateException("simulated failure after local credential transfer");
            }));

        TransactionTemplate check = new TransactionTemplate(transactionManager);
        check.execute(status -> {
            User web = users.findById(f.website().getId()).orElseThrow();
            User discord = users.findById(f.legacy().getId()).orElseThrow();
            assertEquals("synthetic-google-localrollback@example.invalid", web.getEmail());
            assertEquals("local-password-hash", web.getPasswordHash());
            assertNull(web.getMergedIntoUser());
            assertNull(discord.getEmail());
            assertNull(discord.getPasswordHash());
            assertEquals(0L, web.getAuthVersion());
            assertEquals(0L, discord.getAuthVersion());
            assertFalse(consolidationAudit.existsByAbsorbedUserId(web.getId()));
            return null;
        });
    }

    @Test
    @Transactional(isolation = Isolation.SERIALIZABLE)
    void sparseMergeCannotAbsorbOtherCommunityRecordsOnRealMariaDb() {
        SparseFixture f = sparseFixture("block", 992224440002L);
        Community community = new Community();
        community.setName("Synthetic website restriction");
        community = communities.saveAndFlush(community);
        UserCommunityStatus membership = new UserCommunityStatus();
        membership.setUser(f.website());
        membership.setCommunity(community);
        membership.setMemberSince(LocalDateTime.now());
        membership.setApproved(true);
        membership.setIsVip(false);
        membership.setIsPartner(false);
        membership.setBanned(false);
        membership.setBirthdayMentionable(false);
        memberships.saveAndFlush(membership);

        assertThrows(ResponseStatusException.class,
            () -> sparseMerge.consolidate(f.website(), f.proof()));
        assertEquals("synthetic-google-block@example.invalid", f.website().getEmail());
        assertNull(f.website().getMergedIntoUser());
        assertFalse(consolidationAudit.existsByAbsorbedUserId(f.website().getId()));
    }

}
