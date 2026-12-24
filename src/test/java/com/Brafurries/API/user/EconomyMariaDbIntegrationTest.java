package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.EconomyDtos.*;
import static com.Brafurries.API.user.dto.RolePanelDtos.*;
import static com.Brafurries.API.user.dto.AntiSpamDtos.*;

import com.Brafurries.API.user.dto.GuildManagementDtos.GuildChannel;
import com.Brafurries.API.user.dto.GuildManagementDtos.GuildCategory;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.Brafurries.API.entity.community.Community;
import com.Brafurries.API.entity.community.CommunityAuditLog;
import com.Brafurries.API.entity.community.CommunityDiscord;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.Brafurries.API.repository.community.CommunityDiscordRepository;
import com.Brafurries.API.repository.user.UserRepository;
import com.Brafurries.API.user.GuildManagementAccessService.AuthorizedGuild;
import com.Brafurries.API.user.dto.GuildManagementDtos.BotCapabilities;
import com.Brafurries.API.user.dto.GuildManagementDtos.GuildResources;
import com.Brafurries.API.user.dto.GuildManagementDtos.GuildRole;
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

/**
 * Economy SQL against the Database-owned schema (baseline + V20261222_005) at
 * an exact reviewed SHA, in a private disposable container with synthetic data.
 */
@EnabledIfEnvironmentVariable(named = "BRF_ECONOMY_JDBC_INTEGRATION", matches = "true")
@Testcontainers
class EconomyMariaDbIntegrationTest {
    private static final String GUILD = "880000000000000001";
    private static final long GUILD_ID = Long.parseLong(GUILD);
    // Anti-spam exemptions store real-looking snowflakes (the Database checks the format).
    private static final String SPAM_ROLE = "1100000000000000501";
    private static final String SPAM_TEXT = "1100000000000000601";
    private static final String SPAM_VOICE = "1100000000000000602";
    private static final String SPAM_CATEGORY = "1100000000000000650";

    @Container
    static MariaDBContainer<?> database = new MariaDBContainer<>("mariadb:10.6.28")
        .withDatabaseName("brf_economy_disposable")
        .withUsername("brf_economy_synthetic")
        .withPassword("brf_economy_synthetic_password")
        .withInitScript("economy_schema.sql");

    private JdbcTemplate jdbc;
    private CommunityAuditLogRepository audits;
    private EconomyService service;
    private final Authentication auth = mock(Authentication.class);
    private int community;
    private int ana;
    private int bia;
    private int outsider;
    private RolePanelService panels;
    private AntiSpamService antiSpam;
    private GuildActorService actors;

    private static GuildRole role(String id, String name, boolean editable, Boolean sensitive, Boolean byActor) {
        return new GuildRole(id, name, 10, false, editable, sensitive, byActor);
    }

    @BeforeEach
    void setUp() {
        SingleConnectionDataSource dataSource = new SingleConnectionDataSource(
            database.getJdbcUrl(), database.getUsername(), database.getPassword(), true);
        jdbc = new JdbcTemplate(dataSource);
        for (String table : List.of("discord_antispam_incidents", "discord_antispam_exemptions", "discord_antispam_settings", "discord_role_panel_options", "discord_role_panels", "guild_level_reward_grants",
            "guild_level_rewards", "guild_level_roles", "user_temp_roles", "economy_owned_roles", "community_team_role_discord_roles", "portaria_base_config",
            "config_server_settings", "user_inventory", "community_store", "user_economy", "config_economy",
            "user_community_status", "user_discord", "community_discord", "communities", "users")) {
            jdbc.update("DELETE FROM " + table + " WHERE 1=1");
        }
        jdbc.update("INSERT INTO communities (name) VALUES ('Synthetic economy')");
        community = jdbc.queryForObject("SELECT MAX(id) FROM communities", Integer.class);
        jdbc.update("INSERT INTO community_discord (community_id, guild_id, name, active) VALUES (?, ?, 'g', 1)",
            community, GUILD_ID);
        ana = user("ana_platform", "Ana na comunidade", "ana_discord", 900000000000000001L);
        bia = user("bia_platform", null, "bia_discord", 900000000000000002L);
        outsider = user("fora_platform", null, "fora_discord", 900000000000000003L);
        jdbc.update("DELETE FROM user_community_status WHERE user_id = ?", outsider);

        GuildManagementAccessService access = mock(GuildManagementAccessService.class);
        GuildResources resources = new GuildResources(GUILD, List.of(
            role("501", "Destaque", true, false, true),
            role("502", "Admin", true, true, true),
            role("503", "Acima do bot", false, false, true),
            role("504", "Acima de mim", true, false, false),
            role("505", "Sensibilidade desconhecida", true, null, true),
            role("506", "Cor roxa", true, false, true),
            role("507", "Visitante", true, false, true),
            role("508", "Membro", true, false, true),
            role("509", "Cor azul", true, false, true),
            role(SPAM_ROLE, "Parceiros", true, false, true)
        ), List.of(new GuildChannel("601", "cargos", "text", null), new GuildChannel("602", "voz", "voice", null),
            new GuildChannel(SPAM_TEXT, "geral", "text", null), new GuildChannel(SPAM_VOICE, "palco", "voice", null)),
            List.of(new GuildCategory(SPAM_CATEGORY, "Staff")), new BotCapabilities(true, true, true, List.of()));
        when(access.authorize(auth, GUILD)).thenReturn(new AuthorizedGuild(1L, resources));

        Community entity = new Community();
        entity.setId(community);
        CommunityDiscord link = new CommunityDiscord();
        link.setCommunity(entity);
        link.setGuildId(GUILD_ID);
        CommunityDiscordRepository links = mock(CommunityDiscordRepository.class);
        when(links.findByGuildId(GUILD_ID)).thenReturn(Optional.of(link));
        audits = mock(CommunityAuditLogRepository.class);
        User actor = new User();
        actor.setId(ana);

        actors = mock(GuildActorService.class);
        when(actors.authorized(eq(auth), eq(GUILD), any())).thenReturn(new GuildActorService.GuildActor(GUILD, 1L, link, actor));
        panels = new RolePanelService(access, actors, jdbc, new DataSourceTransactionManager(dataSource));
        antiSpam = new AntiSpamService(access, actors, jdbc, new DataSourceTransactionManager(dataSource));

        service = new EconomyService(access, links, audits, mock(UserRepository.class), jdbc, new ObjectMapper(),
            new DataSourceTransactionManager(dataSource)) {
            @Override
            User actor(Authentication authentication) {
                return actor;
            }
        };
    }

    private int user(String username, String communityName, String discordName, long snowflake) {
        jdbc.update("INSERT INTO users (username, display_name) VALUES (?, ?)", username, username);
        int id = jdbc.queryForObject("SELECT MAX(id) FROM users", Integer.class);
        jdbc.update("INSERT INTO user_discord (user_id, discord_user_id, username, display_name) VALUES (?, ?, ?, ?)",
            id, snowflake, discordName, discordName);
        jdbc.update("INSERT INTO user_community_status (user_id, community_id, display_name, member_since) VALUES (?, ?, ?, UTC_TIMESTAMP())",
            id, community, communityName);
        return id;
    }

    private HttpStatus status(Runnable call) {
        ResponseStatusException error = assertThrows(ResponseStatusException.class, call::run);
        return HttpStatus.valueOf(error.getStatusCode().value());
    }

    private EconomyConfigUpdateRequest config(double tax, double triple, int perMessage, int cap) {
        return new EconomyConfigUpdateRequest(true, " Patinhas ", "🐾", 50, tax,
            new BetOdds(triple, 15.0, 30.0), new MessageRewards(perMessage, cap, 45));
    }

    @Test
    void settingsUseLegacyDefaultsThenUpsertWithoutTouchingBumpColumns() {
        EconomyConfig initial = service.getConfig(auth, GUILD);
        assertEquals(EconomyService.defaultConfig(), initial);

        EconomyConfig saved = service.updateConfig(auth, GUILD, config(2.555, 5, 3, 300));
        assertEquals("Patinhas", saved.currencyName());
        assertEquals("🐾", saved.currencySymbol());
        assertEquals(2.56, saved.transferTaxPercent());
        assertEquals(new MessageRewards(3, 300, 45), saved.messageRewards());
        assertEquals(1, jdbc.queryForObject(
            "SELECT COUNT(*) FROM config_economy WHERE server_guild_id = ? AND bump_reward_enabled = 0 "
                + "AND bump_points IS NULL AND economy_enabled = 1", Integer.class, GUILD_ID));

        jdbc.update("UPDATE config_economy SET bump_reward_enabled = 1, bump_points = 10");
        service.updateConfig(auth, GUILD, config(0, 5, 0, 0));
        assertEquals(1, jdbc.queryForObject(
            "SELECT COUNT(*) FROM config_economy WHERE bump_reward_enabled = 1 AND bump_points = 10 AND message_points = 0",
            Integer.class));

        ArgumentCaptor<CommunityAuditLog> audit = ArgumentCaptor.forClass(CommunityAuditLog.class);
        verify(audits, times(2)).save(audit.capture());
        assertEquals("ECONOMY_CONFIG_UPDATED", audit.getValue().getAction());

        // Saving the same values again writes nothing.
        service.updateConfig(auth, GUILD, config(0, 5, 0, 0));
        verify(audits, times(2)).save(any());
    }

    @Test
    void dailyRewardIsSavedValidatedAndKeptWhenAnOlderClientOmitsIt() {
        EconomyConfigUpdateRequest base = config(0, 5, 0, 0);
        EconomyConfigUpdateRequest withDaily = new EconomyConfigUpdateRequest(base.enabled(), base.currencyName(),
            base.currencySymbol(), base.birthdayCoins(), base.transferTaxPercent(), base.betOdds(),
            base.messageRewards(), new DailyReward(50, 10, 5));
        assertEquals(new DailyReward(50, 10, 5), service.updateConfig(auth, GUILD, withDaily).dailyReward());
        assertEquals(1, jdbc.queryForObject("""
            SELECT COUNT(*) FROM config_economy WHERE server_guild_id = ?
              AND daily_reward_coins = 50 AND daily_streak_bonus = 10 AND daily_streak_max_days = 5
            """, Integer.class, GUILD_ID));

        // An older Front sends no dailyReward: the stored values stay.
        EconomyConfig kept = service.updateConfig(auth, GUILD, config(1, 5, 0, 0));
        assertEquals(new DailyReward(50, 10, 5), kept.dailyReward());

        for (DailyReward invalid : java.util.List.of(new DailyReward(-1, 0, 7), new DailyReward(10, 100_001, 7),
                new DailyReward(10, 0, 0), new DailyReward(10, 0, 366))) {
            EconomyConfigUpdateRequest bad = new EconomyConfigUpdateRequest(base.enabled(), base.currencyName(),
                base.currencySymbol(), base.birthdayCoins(), base.transferTaxPercent(), base.betOdds(),
                base.messageRewards(), invalid);
            assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(() -> service.updateConfig(auth, GUILD, bad)));
        }
    }

    @Test
    void settingsRejectInvalidValues() {
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(() -> service.updateConfig(auth, GUILD, config(51, 5, 0, 0))));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(() -> service.updateConfig(auth, GUILD, config(0, 60, 0, 0))));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(() -> service.updateConfig(auth, GUILD, config(0, 5, 5, 0))));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM config_economy", Integer.class));
    }

    @Test
    void storeItemsLifecycleWithStockAndArchive() {
        StoreItem created = service.createItem(auth, GUILD, new StoreItemRequest(
            " Adesivo ", "Um adesivo", 100, "https://cdn.example/a.png", 10, false, true, StoreItemKind.ITEM, null, null));
        assertEquals("Adesivo", created.name());
        assertEquals(10, created.stockTotal());
        assertEquals(10, created.stockAvailable());

        jdbc.update("UPDATE community_store SET quantity_available = 7 WHERE id = ?", created.id());
        StoreItem grown = service.updateItem(auth, GUILD, created.id(), new StoreItemRequest(
            "Adesivo", null, 120, null, 15, true, false, StoreItemKind.ITEM, null, null));
        assertEquals(12, grown.stockAvailable());
        assertFalse(grown.active());
        assertTrue(grown.allowMultiple());

        StoreItem unlimited = service.updateItem(auth, GUILD, created.id(), new StoreItemRequest(
            "Adesivo", null, 120, null, null, true, true, StoreItemKind.ITEM, null, null));
        assertNull(unlimited.stockTotal());
        assertNull(unlimited.stockAvailable());

        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(() -> service.updateItem(auth, GUILD, created.id(),
            new StoreItemRequest("Adesivo", null, 120, null, null, true, true, StoreItemKind.TEMPORARY_ROLE, "501", 3600L))));

        service.archiveItem(auth, GUILD, created.id());
        assertTrue(service.listStore(auth, GUILD, false).items().isEmpty());
        assertEquals(1, service.listStore(auth, GUILD, true).items().size());
        assertEquals(1, jdbc.queryForObject(
            "SELECT COUNT(*) FROM community_store WHERE archived_at IS NOT NULL AND active = 0", Integer.class));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(() -> service.updateItem(auth, GUILD, created.id(),
            new StoreItemRequest("Adesivo", null, 1, null, null, false, true, StoreItemKind.ITEM, null, null))));
    }

    @Test
    void temporaryRoleServicesOnlySellSafeRoles() {
        StoreItem service1 = service.createItem(auth, GUILD, new StoreItemRequest(
            "Destaque por 1 dia", null, 500, null, 99, false, true, StoreItemKind.TEMPORARY_ROLE, "501", 86_400L));
        assertEquals(StoreItemKind.TEMPORARY_ROLE, service1.kind());
        assertEquals("501", service1.roleId());
        assertEquals(86_400L, service1.durationSeconds());
        assertNull(service1.stockTotal());
        assertEquals(1, jdbc.queryForObject(
            "SELECT COUNT(*) FROM community_store WHERE service_type='TEMPORARY_ROLE' AND service_guild_id=? "
                + "AND is_service = b'1' AND quantity_total = 0", Integer.class, GUILD_ID));

        for (String roleId : List.of("502", "503", "504", "505", "999", GUILD)) {
            assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(() -> service.createItem(auth, GUILD, new StoreItemRequest(
                "Cargo", null, 10, null, null, false, true, StoreItemKind.TEMPORARY_ROLE, roleId, 3600L))), roleId);
        }
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(() -> service.createItem(auth, GUILD, new StoreItemRequest(
            "Cargo", null, 10, null, null, false, true, StoreItemKind.TEMPORARY_ROLE, "501", 30L))));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(() -> service.createItem(auth, GUILD, new StoreItemRequest(
            "Legado", null, 10, null, null, false, true, StoreItemKind.LEGACY_SERVICE, null, null))));
    }

    @Test
    void legacyServicesKeepTheirShapeAndOtherCommunitiesAreInvisible() {
        jdbc.update("INSERT INTO community_store (community_id, owner_user_id, item_name, item_price, is_service, duration) "
            + "VALUES (?, NULL, 'VIP legado', 300, b'1', 2592000)", community);
        int legacy = jdbc.queryForObject("SELECT MAX(id) FROM community_store", Integer.class);
        jdbc.update("INSERT INTO communities (name) VALUES ('Outra')");
        int other = jdbc.queryForObject("SELECT MAX(id) FROM communities", Integer.class);
        jdbc.update("INSERT INTO community_store (community_id, owner_user_id, item_name, item_price) VALUES (?, NULL, 'Alheio', 1)", other);
        int foreign = jdbc.queryForObject("SELECT MAX(id) FROM community_store", Integer.class);

        List<StoreItem> items = service.listStore(auth, GUILD, true).items();
        assertEquals(1, items.size());
        assertEquals(StoreItemKind.LEGACY_SERVICE, items.get(0).kind());

        StoreItem renamed = service.updateItem(auth, GUILD, legacy, new StoreItemRequest(
            "VIP mensal", "30 dias", 350, null, 5, true, true, StoreItemKind.LEGACY_SERVICE, "501", 60L));
        assertEquals("VIP mensal", renamed.name());
        assertEquals(2_592_000L, renamed.durationSeconds());
        assertNull(renamed.roleId());

        assertEquals(HttpStatus.NOT_FOUND, status(() -> service.archiveItem(auth, GUILD, foreign)));
        jdbc.update("DELETE FROM community_store WHERE community_id = ?", other);
        jdbc.update("DELETE FROM communities WHERE id = ?", other);
    }

    @Test
    void balancesRankByGuildWithCommunityNamesAndSearch() {
        jdbc.update("INSERT INTO user_economy (server_guild_id, user_id, bank_balance) VALUES (?, ?, 50), (?, ?, 200)",
            GUILD_ID, ana, GUILD_ID, bia);

        BalancesResponse all = service.listBalances(auth, GUILD, null, 0);
        assertEquals(2, all.total());
        assertEquals(250, all.circulating());
        assertEquals("bia_discord", all.items().get(0).displayName());
        assertEquals(1, all.items().get(0).rank());
        assertEquals("Ana na comunidade", all.items().get(1).displayName());
        assertEquals("ana_discord", all.items().get(1).username());
        assertEquals(2, all.items().get(1).rank());

        BalancesResponse found = service.listBalances(auth, GUILD, "@ana_disc", 0);
        assertEquals(1, found.total());
        assertEquals(2, found.items().get(0).rank());
        assertEquals(0, service.listBalances(auth, GUILD, "100%_", 0).total());
    }

    @Test
    void adjustmentsAreAuditedNeverNegativeAndOnlyForMembers() {
        jdbc.update("INSERT INTO user_economy (server_guild_id, user_id, bank_balance) VALUES (?, ?, 50)", GUILD_ID, ana);

        BalanceAdjustmentResponse added = service.adjustBalance(auth, GUILD, ana,
            new BalanceAdjustmentRequest(BalanceOperation.ADD, 25, "Prêmio do evento"));
        assertEquals(50, added.previousBalance());
        assertEquals(75, added.balance());

        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(() -> service.adjustBalance(auth, GUILD, ana,
            new BalanceAdjustmentRequest(BalanceOperation.ADD, -100, "Correção"))));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(() -> service.adjustBalance(auth, GUILD, ana,
            new BalanceAdjustmentRequest(BalanceOperation.SET, 10, "x"))));

        BalanceAdjustmentResponse created = service.adjustBalance(auth, GUILD, bia,
            new BalanceAdjustmentRequest(BalanceOperation.SET, 300, "Saldo inicial"));
        assertEquals(0, created.previousBalance());
        assertEquals(300, created.balance());

        assertEquals(HttpStatus.NOT_FOUND, status(() -> service.adjustBalance(auth, GUILD, outsider,
            new BalanceAdjustmentRequest(BalanceOperation.SET, 1, "Não é membro"))));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM user_economy WHERE user_id = ?", Integer.class, outsider));

        ArgumentCaptor<CommunityAuditLog> audit = ArgumentCaptor.forClass(CommunityAuditLog.class);
        verify(audits, times(2)).save(audit.capture());
        assertEquals("ECONOMY_BALANCE_ADJUSTED", audit.getAllValues().get(0).getAction());
        assertEquals(String.valueOf(ana), audit.getAllValues().get(0).getTargetId());
        assertTrue(audit.getAllValues().get(0).getMetadata().contains("\"previousBalance\":50"));
        assertTrue(audit.getAllValues().get(0).getMetadata().contains("Prêmio do evento"));
    }

    private StoreItemRequest equippable(String name, String roleId, Integer stock) {
        return new StoreItemRequest(name, null, 300, null, stock, true, true, StoreItemKind.EQUIPPABLE_ROLE, roleId, null);
    }

    @Test
    void equippableRolesAreOnePerMemberAndExclusiveToTheStore() {
        StoreItem purple = service.createItem(auth, GUILD, equippable("Cor roxa", "506", 50));
        assertEquals(StoreItemKind.EQUIPPABLE_ROLE, purple.kind());
        assertEquals("506", purple.roleId());
        assertFalse(purple.allowMultiple());
        assertEquals(50, purple.stockTotal());
        assertNull(purple.durationSeconds());
        assertEquals("EQUIPPABLE_ROLE", jdbc.queryForObject(
            "SELECT CONCAT(service_type, ':', is_service + 0, ':', service_guild_id) FROM community_store WHERE id = ?",
            String.class, purple.id()).split(":")[0]);

        // The same role cannot be sold again, temporarily or as another equippable item.
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(() -> service.createItem(auth, GUILD, equippable("Outra roxa", "506", null))));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(() -> service.createItem(auth, GUILD,
            new StoreItemRequest("Roxa por 1 dia", null, 50, null, null, false, true, StoreItemKind.TEMPORARY_ROLE, "506", 86_400L))));

        // Roles Coddy already manages for something else would be removed on unequip.
        jdbc.update("INSERT INTO portaria_base_config (server_guild_id, visitante_role_id) VALUES (?, 507)", GUILD_ID);
        ResponseStatusException portaria = assertThrows(ResponseStatusException.class,
            () -> service.createItem(auth, GUILD, equippable("Visitante", "507", null)));
        assertTrue(portaria.getReason().contains("Portaria"));
        jdbc.update("INSERT INTO config_server_settings (server_guild_id, auto_join_role_ids) VALUES (?, '1, 508')", GUILD_ID);
        ResponseStatusException autoJoin = assertThrows(ResponseStatusException.class,
            () -> service.createItem(auth, GUILD, equippable("Membro", "508", null)));
        assertTrue(autoJoin.getReason().contains("cargos automáticos"));
        // A snowflake that only shares digits is not a match.
        jdbc.update("UPDATE config_server_settings SET auto_join_role_ids = '15090' WHERE server_guild_id = ?", GUILD_ID);
        assertEquals("509", service.createItem(auth, GUILD, equippable("Cor azul", "509", null)).roleId());
        // Unlimited stock on creation (also for ordinary items) is stored as NULL.
        assertNull(service.createItem(auth, GUILD,
            new StoreItemRequest("Brinde", null, 10, null, null, true, true, StoreItemKind.ITEM, null, null)).stockTotal());

        // Editing keeps the role and the one-per-member rule; stock and presentation change.
        StoreItem edited = service.updateItem(auth, GUILD, purple.id(), new StoreItemRequest(
            "Roxo intenso", "Brilha", 400, null, 60, true, false, StoreItemKind.EQUIPPABLE_ROLE, "501", null));
        assertEquals("506", edited.roleId());
        assertEquals("Roxo intenso", edited.name());
        assertFalse(edited.allowMultiple());
        assertFalse(edited.active());
        assertEquals(60, edited.stockTotal());
    }

    @Test
    void membersSeeAndEquipOnlyTheirOwnRolesAndCoddyGetsAPendingChange() {
        StoreItem purple = service.createItem(auth, GUILD, equippable("Cor roxa", "506", null));
        jdbc.update("""
            INSERT INTO economy_owned_roles (community_id, guild_id, owner_user_id, discord_user_id, role_id, store_item_id,
                                             equipped, sync_status)
            VALUES (?, ?, ?, 900000000000000001, 506, ?, 1, 'APPLIED'), (?, ?, ?, 900000000000000002, 506, ?, 1, 'APPLIED')
            """, community, GUILD_ID, ana, purple.id(), community, GUILD_ID, bia, purple.id());
        long anaRole = jdbc.queryForObject("SELECT id FROM economy_owned_roles WHERE owner_user_id = ?", Long.class, ana);
        long biaRole = jdbc.queryForObject("SELECT id FROM economy_owned_roles WHERE owner_user_id = ?", Long.class, bia);
        assertEquals(2, service.listStore(auth, GUILD, false).items().get(0).ownersCount());

        User me = new User();
        me.setId(ana);
        MemberStoreRolesService members = new MemberStoreRolesService(mock(UserRepository.class), jdbc) {
            @Override
            User actor(Authentication authentication) {
                return me;
            }
        };
        List<OwnedRole> mine = members.list(auth).roles();
        assertEquals(1, mine.size());
        assertEquals(new OwnedRole(anaRole, GUILD, "g", "506", "Cor roxa", true, "APPLIED"), mine.get(0));

        OwnedRole off = members.setEquipped(auth, anaRole, false);
        assertFalse(off.equipped());
        assertEquals("PENDING", off.syncStatus());
        long version = jdbc.queryForObject("SELECT version FROM economy_owned_roles WHERE id = ?", Long.class, anaRole);
        members.setEquipped(auth, anaRole, false);
        assertEquals(version, jdbc.queryForObject("SELECT version FROM economy_owned_roles WHERE id = ?", Long.class, anaRole));

        // A failed attempt can be retried with the same state.
        jdbc.update("UPDATE economy_owned_roles SET sync_status = 'FAILED' WHERE id = ?", anaRole);
        assertEquals("PENDING", members.setEquipped(auth, anaRole, false).syncStatus());

        assertEquals(HttpStatus.NOT_FOUND, status(() -> members.setEquipped(auth, biaRole, false)));
        assertEquals(1, jdbc.queryForObject("SELECT equipped FROM economy_owned_roles WHERE id = ?", Integer.class, biaRole));
    }

    @Test
    void membersSeeTheirActiveTemporaryRolesWithOriginButNotStaffReasonsOrPortaria() {
        int cd = jdbc.queryForObject("SELECT id FROM community_discord WHERE guild_id = ?", Integer.class, GUILD_ID);
        long anaDiscord = 900000000000000001L;
        long anaLink = jdbc.queryForObject("SELECT id FROM user_discord WHERE user_id = ?", Long.class, ana);
        jdbc.update("INSERT INTO portaria_base_config (server_guild_id, visitante_role_id) VALUES (?, 507)", GUILD_ID);
        // API/store grant: UTC clock.
        jdbc.update("""
            INSERT INTO user_temp_roles (disc_community_id, role_id, expiring_date, reason, community_id, guild_id,
              discord_user_id, grant_source, request_id, status, sync_status, created_by_user_id, updated_by_user_id)
            VALUES (?, 501, UTC_TIMESTAMP(6) + INTERVAL 2 HOUR, 'Compra na loja do Coddy: Destaque', ?, ?, ?, 'MANUAL',
              UUID(), 'ACTIVE', 'APPLIED', ?, ?)
            """, cd, community, GUILD_ID, anaDiscord, ana, ana);
        // Unmarked legacy grants: Coddy wall time (UTC-3), linked through user_discord.
        String wall = "UTC_TIMESTAMP(6) - INTERVAL 3 HOUR";
        jdbc.update("""
            INSERT INTO user_temp_roles (disc_community_id, disc_user_id, role_id, expiring_date, reason, grant_source, status)
            VALUES (?, ?, 506, %1$s + INTERVAL 3 DAY, 'Aniversário', 'LEGACY', 'ACTIVE'),
                   (?, ?, 509, %1$s + INTERVAL 1 DAY, 'castigo por spam', 'LEGACY', 'ACTIVE'),
                   (?, ?, 507, %1$s + INTERVAL 5 DAY, 'Cargo visitante temporário', 'LEGACY', 'ACTIVE'),
                   (?, ?, 508, %1$s - INTERVAL 1 MINUTE, 'Aniversário', 'LEGACY', 'ACTIVE')
            """.formatted(wall), cd, anaLink, cd, anaLink, cd, anaLink, cd, anaLink);
        // A legacy grant already converted to UTC (marked) is read as UTC.
        jdbc.update("""
            INSERT INTO user_temp_roles (disc_community_id, disc_user_id, role_id, expiring_date, expiry_clock, reason,
              grant_source, status)
            VALUES (?, ?, 505, UTC_TIMESTAMP(6) + INTERVAL 12 HOUR, 'UTC', 'Bump Individual Reward', 'LEGACY', 'ACTIVE')
            """, cd, anaLink);
        long biaLink = jdbc.queryForObject("SELECT id FROM user_discord WHERE user_id = ?", Long.class, bia);
        jdbc.update("""
            INSERT INTO user_temp_roles (disc_community_id, disc_user_id, role_id, expiring_date, reason, grant_source, status)
            VALUES (?, ?, 505, NOW() + INTERVAL 1 DAY, 'Aniversário', 'LEGACY', 'ACTIVE')
            """, cd, biaLink);

        MemberStoreRolesService members = new MemberStoreRolesService(mock(UserRepository.class), jdbc);
        java.time.Instant now = java.time.Instant.now();
        List<ActiveTemporaryRole> active = members.activeTemporaryRoles(ana, now);

        assertEquals(List.of("506", "509", "505", "501"), active.stream().map(ActiveTemporaryRole::roleId).toList());
        assertEquals(List.of("Aniversário", "Dado pela equipe", "Recompensa de bump", "Loja: Destaque"),
            active.stream().map(ActiveTemporaryRole::origin).toList());
        // Each clock gives the right remaining time (a few seconds of slack for the test run).
        long birthday = active.get(0).expiresAt().getEpochSecond() - now.getEpochSecond();
        long store = active.get(3).expiresAt().getEpochSecond() - now.getEpochSecond();
        long converted = active.get(2).expiresAt().getEpochSecond() - now.getEpochSecond();
        assertTrue(Math.abs(converted - 12 * 3600) < 60, "converted remaining " + converted);
        assertTrue(Math.abs(birthday - 3 * 86400) < 60, "legacy remaining " + birthday);
        assertTrue(Math.abs(store - 7200) < 60, "manual remaining " + store);
        assertEquals("g", active.get(0).guildName());
    }

    @Test
    void purchaseRequirementsAreOptionalValidatedAndKeptWhenUnchanged() {
        StoreItem free = service.createItem(auth, GUILD, new StoreItemRequest(
            "Adesivo", null, 10, null, null, true, true, StoreItemKind.ITEM, null, null));
        assertNull(free.requiredMinLevel());
        assertNull(free.requiredRoleId());

        // Any role of the server works as a requirement, even one Coddy could not grant.
        StoreItem gated = service.createItem(auth, GUILD, new StoreItemRequest(
            "Broche raro", null, 50, null, null, false, true, StoreItemKind.ITEM, null, null, 10, "503"));
        assertEquals(10, gated.requiredMinLevel());
        assertEquals("503", gated.requiredRoleId());
        assertEquals("Acima do bot", gated.requiredRoleName());
        assertEquals(GUILD_ID, jdbc.queryForObject(
            "SELECT required_role_guild_id FROM community_store WHERE id = ?", Long.class, gated.id()));

        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(() -> service.createItem(auth, GUILD, new StoreItemRequest(
            "x", null, 1, null, null, false, true, StoreItemKind.ITEM, null, null, 0, null))));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(() -> service.createItem(auth, GUILD, new StoreItemRequest(
            "x", null, 1, null, null, false, true, StoreItemKind.ITEM, null, null, 1001, null))));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(() -> service.createItem(auth, GUILD, new StoreItemRequest(
            "x", null, 1, null, null, false, true, StoreItemKind.ITEM, null, null, null, "999"))));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(() -> service.createItem(auth, GUILD, new StoreItemRequest(
            "x", null, 1, null, null, false, true, StoreItemKind.ITEM, null, null, null, GUILD))));

        // A role configured from another server of the community survives edits that keep it.
        jdbc.update("UPDATE community_store SET required_role_guild_id = 77, required_role_id = 777, required_role_name = 'Lá' WHERE id = ?",
            gated.id());
        StoreItem kept = service.updateItem(auth, GUILD, gated.id(), new StoreItemRequest(
            "Broche raro", null, 60, null, null, false, true, StoreItemKind.ITEM, null, null, 12, "777"));
        assertEquals("777", kept.requiredRoleId());
        assertEquals("Lá", kept.requiredRoleName());
        assertEquals(12, kept.requiredMinLevel());
        assertEquals(77L, jdbc.queryForObject("SELECT required_role_guild_id FROM community_store WHERE id = ?", Long.class, gated.id()));

        // Clearing removes both requirements; requirements also work on role items.
        StoreItem cleared = service.updateItem(auth, GUILD, gated.id(), new StoreItemRequest(
            "Broche raro", null, 60, null, null, false, true, StoreItemKind.ITEM, null, null, null, null));
        assertNull(cleared.requiredMinLevel());
        assertNull(cleared.requiredRoleId());
        StoreItem role = service.createItem(auth, GUILD, new StoreItemRequest(
            "Destaque VIP", null, 500, null, null, false, true, StoreItemKind.TEMPORARY_ROLE, "501", 86_400L, 5, "506"));
        assertEquals("506", role.requiredRoleId());
        assertEquals(5, role.requiredMinLevel());
    }

    private RolePanelRequest panel(String title, Integer max, String... roles) {
        List<RolePanelOptionRequest> options = java.util.Arrays.stream(roles)
            .map(role -> new RolePanelOptionRequest(role, null, null, null)).toList();
        return new RolePanelRequest("601", title, null, RolePanelStyle.BUTTONS, max, null, null, options);
    }

    @Test
    void rolePanelsOwnTheirRolesAndValidateEverythingCoddyWillShow() {
        RolePanel colors = panels.create(auth, GUILD, new RolePanelRequest("601", " Cores ", "Escolha uma cor",
            RolePanelStyle.SELECT, 1, "508", 5, List.of(
                new RolePanelOptionRequest("506", null, "Roxo vibrante", "🟣"),
                new RolePanelOptionRequest("509", "Azulzinho", null, "<:azul:123456789012345678>"))));
        assertEquals("Cores", colors.title());
        assertEquals(RolePanelStyle.SELECT, colors.style());
        assertEquals(1, colors.maxChoices());
        assertEquals("508", colors.requiredRoleId());
        assertEquals("Membro", colors.requiredRoleName());
        assertEquals(5, colors.requiredMinLevel());
        assertEquals(RolePanelStatus.PENDING, colors.status());
        assertEquals(List.of("Cor roxa", "Azulzinho"), colors.options().stream().map(RolePanelOption::label).toList());
        assertEquals("<:azul:123456789012345678>", colors.options().get(1).emoji());

        // A role belongs to one panel, and the store and level roles cannot reuse it (and vice versa).
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> panels.create(auth, GUILD, panel("Outro", null, "506"))));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(() -> service.createItem(auth, GUILD, equippable("Roxo", "506", null))));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(() -> service.createItem(auth, GUILD,
            new StoreItemRequest("Azul por 1 dia", null, 50, null, null, false, true, StoreItemKind.TEMPORARY_ROLE, "509", 86_400L))));
        service.createItem(auth, GUILD, equippable("Destaque", "501", null));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> panels.create(auth, GUILD, panel("Loja", null, "501"))));
        jdbc.update("INSERT INTO guild_level_roles (guild_id, role_id, role_name, min_level) VALUES (?, 507, 'Visitante', 10)", GUILD_ID);
        ResponseStatusException level = assertThrows(ResponseStatusException.class,
            () -> panels.create(auth, GUILD, panel("Nível", null, "507")));
        assertTrue(level.getReason().contains("cargos por nível"));
        assertEquals("um painel de cargos", service.roleUsedOutsideLevels(GUILD_ID, 506));

        // Shape checks.
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(() -> panels.create(auth, GUILD, panel("Admin", null, "502"))));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> panels.create(auth, GUILD, panel("Limite", 3, "505", "504"))));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> panels.create(auth, GUILD,
            new RolePanelRequest("602", "Voz", null, null, null, null, null, List.of(new RolePanelOptionRequest("505", null, null, null))))));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> panels.create(auth, GUILD,
            new RolePanelRequest("601", "Emoji", null, null, null, null, null, List.of(new RolePanelOptionRequest("508", null, null, "abc"))))));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> panels.create(auth, GUILD,
            new RolePanelRequest("601", "Req", null, null, null, "506", null, List.of(new RolePanelOptionRequest("506", null, null, null))))));

        // Editing keeps its own roles, bumps the revision and cannot move a published message.
        RolePanel edited = panels.update(auth, GUILD, colors.id(), panel("Cores", null, "506", "509"));
        assertNull(edited.maxChoices());
        assertEquals(2, jdbc.queryForObject("SELECT desired_revision FROM discord_role_panels WHERE id = ?", Integer.class, colors.id()));
        jdbc.update("UPDATE discord_role_panels SET message_id = 700, channel_id = 600, applied_revision = 2 WHERE id = ?", colors.id());
        assertEquals(RolePanelStatus.PUBLISHED, panels.list(auth, GUILD).panels().get(0).status());
        assertEquals(HttpStatus.CONFLICT, status(() -> panels.update(auth, GUILD, colors.id(), panel("Cores", null, "506"))));

        // Removing keeps the row for Coddy (deleted_at + new revision) and frees the roles.
        panels.remove(auth, GUILD, colors.id());
        assertTrue(panels.list(auth, GUILD).panels().isEmpty());
        assertEquals(3, jdbc.queryForObject("SELECT desired_revision FROM discord_role_panels WHERE id = ?", Integer.class, colors.id()));
        assertNull(service.roleUsedOutsideLevels(GUILD_ID, 506));
        assertEquals(HttpStatus.NOT_FOUND, status(() -> panels.republish(auth, GUILD, colors.id())));
    }

    private static AntiSpamSettings spam(boolean enabled, boolean flood, boolean repeat, boolean mentions,
                                         boolean invites, int timeout, List<String> roles, List<String> channels,
                                         List<String> codes) {
        return new AntiSpamSettings(enabled, flood, 6, 5, repeat, 3, 60, mentions, 6, invites, timeout, true,
            roles, channels, codes);
    }

    @Test
    void antiSpamStoresSettingsAndExemptionsAndListsOnlyThisGuildsIncidents() {
        AntiSpam empty = antiSpam.get(auth, GUILD);
        assertFalse(empty.configured());
        assertFalse(empty.settings().enabled());
        assertEquals(6, empty.settings().floodMessages());

        AntiSpam saved = antiSpam.update(auth, GUILD, spam(true, true, true, true, true, 10,
            List.of(SPAM_ROLE, SPAM_ROLE, " "), List.of(SPAM_TEXT, SPAM_VOICE, SPAM_CATEGORY),
            List.of("https://discord.gg/BraFurries", "abc-1", "discord.com/invite/abc-1")));
        assertTrue(saved.configured());
        assertTrue(saved.settings().enabled());
        assertTrue(saved.settings().invitesEnabled());
        assertEquals(List.of(SPAM_ROLE), saved.settings().exemptRoleIds());
        assertEquals(List.of(SPAM_TEXT, SPAM_VOICE, SPAM_CATEGORY), saved.settings().exemptChannelIds());
        assertEquals(List.of("BraFurries", "abc-1"), saved.settings().allowedInvites());
        assertNotNull(saved.updatedAt());
        verify(actors).audit(any(), eq("ANTISPAM_UPDATED"), eq("DISCORD_ANTISPAM"), eq(GUILD), any());

        assertEquals(HttpStatus.BAD_REQUEST, status(() -> antiSpam.update(auth, GUILD,
            spam(true, false, false, false, false, 10, List.of(), List.of(), List.of()))));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> antiSpam.update(auth, GUILD,
            spam(false, true, true, true, false, 0, List.of(), List.of(), List.of()))));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> antiSpam.update(auth, GUILD,
            spam(false, true, true, true, false, 40321, List.of(), List.of(), List.of()))));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> antiSpam.update(auth, GUILD,
            spam(true, true, true, true, false, 10, List.of("999"), List.of(), List.of()))));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> antiSpam.update(auth, GUILD,
            spam(true, true, true, true, false, 10, List.of(GUILD), List.of(), List.of()))));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> antiSpam.update(auth, GUILD,
            spam(true, true, true, true, false, 10, List.of(), List.of("699"), List.of()))));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> antiSpam.update(auth, GUILD,
            spam(true, true, true, true, true, 10, List.of(), List.of(), List.of("https://evil.example/x")))));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> antiSpam.update(auth, GUILD,
            new AntiSpamSettings(true, true, 2, 5, true, 3, 60, true, 6, false, 10, true, List.of(), List.of(), List.of()))));
        // A refused update leaves what was saved untouched.
        assertEquals(List.of("BraFurries", "abc-1"), antiSpam.get(auth, GUILD).settings().allowedInvites());

        AntiSpam off = antiSpam.update(auth, GUILD, spam(false, true, false, true, false, 60,
            List.of(), List.of(), List.of()));
        assertFalse(off.settings().enabled());
        assertFalse(off.settings().repeatEnabled());
        assertEquals(60, off.settings().timeoutMinutes());
        assertEquals(List.of(), off.settings().allowedInvites());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM discord_antispam_settings", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM discord_antispam_exemptions", Integer.class));

        jdbc.update("""
            INSERT INTO discord_antispam_incidents (guild_id, user_id, user_name, kind, channel_id, deleted_count,
              timeout_minutes, action_error, created_at) VALUES
            (?, 900000000000000002, 'bia', 'FLOOD', 601, 6, 10, NULL, UTC_TIMESTAMP(6) - INTERVAL 1 HOUR),
            (?, 900000000000000002, 'bia', 'INVITE', 601, 1, NULL, 'missing_permissions', UTC_TIMESTAMP(6)),
            (770000000000000009, 900000000000000002, 'bia', 'REPEAT', 601, 3, 10, NULL, UTC_TIMESTAMP(6))
            """, GUILD_ID, GUILD_ID);
        List<AntiSpamIncident> incidents = antiSpam.get(auth, GUILD).incidents();
        assertEquals(2, incidents.size());
        assertEquals(AntiSpamKind.INVITE, incidents.get(0).kind());
        assertNull(incidents.get(0).timeoutMinutes());
        assertEquals("missing_permissions", incidents.get(0).error());
        assertEquals(AntiSpamKind.FLOOD, incidents.get(1).kind());
        assertEquals("900000000000000002", incidents.get(1).userId());
        assertEquals(6, incidents.get(1).deletedCount());
    }
}
