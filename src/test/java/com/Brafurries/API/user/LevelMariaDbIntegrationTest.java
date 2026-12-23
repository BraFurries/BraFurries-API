package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.GuildManagementDtos.*;
import static com.Brafurries.API.user.dto.LevelDtos.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.Brafurries.API.entity.community.Community;
import com.Brafurries.API.entity.community.CommunityDiscord;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.Brafurries.API.repository.community.CommunityDiscordRepository;
import com.Brafurries.API.repository.user.UserDiscordRepository;
import com.Brafurries.API.repository.user.UserRepository;
import com.Brafurries.API.user.GuildManagementAccessService.AuthorizedGuild;
import com.fasterxml.jackson.databind.ObjectMapper;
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

/** Level roles and rewards against the Database-owned schema at an exact reviewed SHA. */
@EnabledIfEnvironmentVariable(named = "BRF_LEVEL_JDBC_INTEGRATION", matches = "true")
@Testcontainers
class LevelMariaDbIntegrationTest {
    private static final String GUILD = "880000000000000001";
    private static final String OTHER = "880000000000000002";
    private static final long GUILD_ID = Long.parseLong(GUILD);
    private static final long DISCORD = 900000000000000000L;

    @Container
    static MariaDBContainer<?> database = new MariaDBContainer<>("mariadb:10.6.28")
        .withDatabaseName("brf_level_disposable")
        .withUsername("brf_level_synthetic")
        .withPassword("brf_level_synthetic_password")
        .withInitScript("level_schema.sql");

    private final Authentication ana = new UsernamePasswordAuthenticationToken("ana@example.test", "n/a", List.of());
    private final CommunityAuditLogRepository audits = mock(CommunityAuditLogRepository.class);
    private JdbcTemplate jdbc;
    private LevelService levels;
    private int community;

    @BeforeEach
    void setUp() {
        SingleConnectionDataSource dataSource = new SingleConnectionDataSource(
            database.getJdbcUrl(), database.getUsername(), database.getPassword(), true);
        jdbc = new JdbcTemplate(dataSource);
        for (String table : List.of("guild_level_reward_grants", "guild_level_rewards", "guild_level_roles",
            "community_store", "config_economy", "user_discord", "community_discord", "communities", "users")) {
            jdbc.update("DELETE FROM " + table + " WHERE 1=1");
        }
        int other = community(OTHER);
        community = community(GUILD);
        jdbc.update("INSERT INTO users (username, display_name) VALUES ('ana', 'Ana')");
        User user = new User();
        user.setId(jdbc.queryForObject("SELECT MAX(id) FROM users", Integer.class));

        GuildManagementAccessService access = mock(GuildManagementAccessService.class);
        CommunityDiscordRepository links = mock(CommunityDiscordRepository.class);
        for (String guild : List.of(GUILD, OTHER)) {
            when(access.authorize(ana, guild)).thenReturn(new AuthorizedGuild(DISCORD, new GuildResources(guild,
                List.of(role("555", "Bronze"), role("556", "Prata"), role("557", "Ouro"), role("558", "Brilho"),
                    new GuildRole("559", "Admin", 3, false, true, true, true)),
                List.of(), List.of(), new BotCapabilities(true, true, true, List.of()))));
            Community entity = new Community();
            entity.setId(guild.equals(GUILD) ? community : other);
            CommunityDiscord link = new CommunityDiscord();
            link.setCommunity(entity);
            link.setGuildId(Long.valueOf(guild));
            link.setActive(true);
            when(links.findByGuildId(Long.valueOf(guild))).thenReturn(Optional.of(link));
        }
        UserRepository users = mock(UserRepository.class);
        when(users.findByEmail("ana@example.test")).thenReturn(Optional.of(user));
        when(audits.save(any())).thenAnswer(call -> call.getArgument(0));
        ObjectMapper json = new ObjectMapper().findAndRegisterModules();
        DataSourceTransactionManager transactions = new DataSourceTransactionManager(dataSource);
        levels = new LevelService(access,
            new GuildActorService(access, links, audits, users, mock(UserDiscordRepository.class), json),
            new EconomyService(access, links, audits, users, jdbc, json, transactions), new LevelStore(jdbc), transactions);
    }

    private int community(String guild) {
        jdbc.update("INSERT INTO communities (name) VALUES (?)", "Synthetic " + guild);
        int id = jdbc.queryForObject("SELECT MAX(id) FROM communities", Integer.class);
        jdbc.update("INSERT INTO community_discord (community_id, guild_id, name, active) VALUES (?, ?, ?, 1)",
            id, Long.valueOf(guild), guild);
        return id;
    }

    private static GuildRole role(String id, String name) {
        return new GuildRole(id, name, 2, false, true, false, true);
    }

    private LevelSetup save(String guild, Object... levelAndRole) {
        List<LevelRoleInput> roles = new java.util.ArrayList<>();
        for (int i = 0; i < levelAndRole.length; i += 2) {
            roles.add(new LevelRoleInput((Integer) levelAndRole[i], (String) levelAndRole[i + 1]));
        }
        return levels.updateRoles(ana, guild, new LevelRolesRequest(roles));
    }

    private static HttpStatus status(Runnable call) {
        return HttpStatus.valueOf(assertThrows(ResponseStatusException.class, call::run).getStatusCode().value());
    }

    private static LevelRewardRequest reward(Integer level, Integer coins, String role, Integer item) {
        return new LevelRewardRequest("LEVEL", level, coins, role, role == null ? null : 24, item);
    }

    @Test void replacesTheListSwapsLevelsAndRetiresWhatLeft() {
        LevelSetup saved = save(GUILD, 10, "556", 5, "555");
        assertEquals(List.of(new LevelRole(5, "555", "Bronze"), new LevelRole(10, "556", "Prata")), saved.roles());
        saved = save(GUILD, 5, "556", 10, "555");
        assertEquals(List.of("556", "555"), saved.roles().stream().map(LevelRole::roleId).toList());
        saved = save(GUILD, 5, "557");
        assertEquals(1, saved.roles().size());
        assertEquals(2, saved.pendingRemoval());
        saved = save(GUILD, 5, "557", 10, "555");
        assertEquals(1, saved.pendingRemoval());
        clearInvocations(audits);
        save(GUILD, 10, "555", 5, "557");
        verify(audits, never()).save(any());
        assertTrue(levels.get(ana, OTHER).roles().isEmpty());
    }

    @Test void refusesRepeatedSensitiveOrSharedRolesAndKeepsTheList() {
        save(GUILD, 5, "555");
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> save(GUILD, 5, "555", 5, "556")));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> save(GUILD, 5, "555", 6, "555")));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> save(GUILD, 0, "556")));
        assertTrue(status(() -> save(GUILD, 5, "559")).is4xxClientError());
        jdbc.update("""
            INSERT INTO community_store (owner_user_id,community_id,item_name,item_price,is_service,duration,service_type,service_guild_id,service_role_id)
            VALUES (NULL,?,'Brilho',10,b'1',3600,'TEMPORARY_ROLE',?,558)""", community, GUILD_ID);
        assertTrue(status(() -> save(GUILD, 5, "558")).is4xxClientError());
        levels.createReward(ana, GUILD, reward(3, null, "557", null));
        assertTrue(status(() -> save(GUILD, 5, "557")).is4xxClientError());
        assertEquals(List.of(new LevelRole(5, "555", "Bronze")), levels.get(ana, GUILD).roles());
    }

    @Test void createsListsAndArchivesRewardsPerGuild() {
        jdbc.update("INSERT INTO community_store (owner_user_id,community_id,item_name,item_price,is_service) VALUES (NULL,?,'Caneca',10,b'0')", community);
        int item = jdbc.queryForObject("SELECT MAX(id) FROM community_store", Integer.class);
        LevelReward created = levels.createReward(ana, GUILD, reward(10, 500, "558", item));
        assertEquals("Brilho", created.roleName());
        assertEquals(24, created.roleHours());
        assertEquals("Caneca", created.itemName());
        assertEquals("Ana", created.createdByName());
        assertTrue(created.itemAvailable());
        levels.createReward(ana, GUILD, new LevelRewardRequest("EVERY", 5, 100, null, null, null));
        assertEquals(List.of("LEVEL", "EVERY"), levels.get(ana, GUILD).rewards().stream().map(LevelReward::trigger).toList());
        assertEquals(HttpStatus.NOT_FOUND, status(() -> levels.removeReward(ana, OTHER, created.id())));
        jdbc.update("UPDATE community_store SET archived_at=UTC_TIMESTAMP(6)");
        assertFalse(levels.get(ana, GUILD).rewards().getFirst().itemAvailable());
        levels.removeReward(ana, GUILD, created.id());
        assertEquals(HttpStatus.NOT_FOUND, status(() -> levels.removeReward(ana, GUILD, created.id())));
        assertEquals(1, levels.get(ana, GUILD).rewards().size());
    }

    @Test void explainsRewardsThatCannotBeGiven() {
        save(GUILD, 5, "555");
        assertTrue(status(() -> levels.createReward(ana, GUILD, reward(5, null, "555", null))).is4xxClientError());
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> levels.createReward(ana, GUILD, reward(5, 0, null, null))));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> levels.createReward(ana, GUILD, reward(5, 0, null, 999999))));
        jdbc.update("""
            INSERT INTO community_store (owner_user_id,community_id,item_name,item_price,is_service,service_type,service_guild_id,service_role_id)
            VALUES (NULL,?,'Equipável',10,b'0','EQUIPPABLE_ROLE',?,558)""", community, GUILD_ID);
        int item = jdbc.queryForObject("SELECT MAX(id) FROM community_store", Integer.class);
        assertEquals("Equipável", levels.createReward(ana, GUILD, reward(5, 0, null, item)).itemName());
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> levels.createReward(ana, OTHER, reward(5, 0, null, item))));
        jdbc.update("INSERT INTO config_economy (server_guild_id, economy_enabled, currency_name, currency_prefix) VALUES (?, 0, 'moedas', '')", GUILD_ID);
        assertEquals(HttpStatus.CONFLICT, status(() -> levels.createReward(ana, GUILD, reward(5, 10, null, null))));
    }
}
