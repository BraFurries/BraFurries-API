package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.GuildAutomationDtos.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Storage must stay in the exact format Coddy reads (core/database.py). Synthetic data only. */
@EnabledIfEnvironmentVariable(named = "BRF_AUTOMATIONS_JDBC_INTEGRATION", matches = "true")
@Testcontainers
class GuildAutomationStoreMariaDbIntegrationTest {
    private static final long GUILD = 880000000000000111L;
    private static final long OTHER_GUILD = 880000000000000222L;

    @Container
    static MariaDBContainer<?> database = new MariaDBContainer<>("mariadb:10.6.28")
        .withDatabaseName("brf_automations_disposable")
        .withUsername("brf_automations_synthetic")
        .withPassword("brf_automations_synthetic_password")
        .withInitScript("automations_schema.sql");

    private JdbcTemplate jdbc;
    private GuildAutomationStore store;

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(new SingleConnectionDataSource(
            database.getJdbcUrl(), database.getUsername(), database.getPassword(), true));
        jdbc.update("SET FOREIGN_KEY_CHECKS=0");
        for (String table : List.of("discord_server_messages", "config_server_settings", "community_discord", "communities"))
            jdbc.update("DELETE FROM " + table + " WHERE 1=1");
        jdbc.update("SET FOREIGN_KEY_CHECKS=1");
        for (long guild : new long[] {GUILD, OTHER_GUILD}) {
            jdbc.update("INSERT INTO communities (name) VALUES (?)", "Comunidade " + guild);
            Integer community = jdbc.queryForObject("SELECT MAX(id) FROM communities", Integer.class);
            jdbc.update("INSERT INTO community_discord (community_id, guild_id, name, active) VALUES (?, ?, 'x', 1)", community, guild);
        }
        store = new GuildAutomationStore(jdbc);
    }

    @Test
    void writesThreadAutomationsInCoddyFormatAndReadsThemBack() {
        store.write(GUILD, new ThreadAutomationsRequest(
            new HashtagMentionsRequest(true, List.of("300", "100", "100"), "77",
                List.of(new HashtagMapping("arte", "501"), new HashtagMapping("#Comissão", "502"))),
            new ThreadOwnerOnlyRequest(true, List.of("900"))));

        var raw = jdbc.queryForMap("""
            SELECT hashtag_role_mentions_enabled e, hashtag_role_mentions_channel_ids c,
                   hashtag_role_mentions_author_role_id a, hashtag_role_mentions_map m,
                   thread_owner_only_enabled te, thread_owner_only_forum_channel_ids tc
            FROM config_server_settings WHERE server_guild_id = ?""", GUILD);
        assertEquals("100,300", raw.get("c"));
        assertEquals(77L, ((Number) raw.get("a")).longValue());
        assertEquals("{\"#arte\":501,\"#Comissão\":502}", raw.get("m"));
        assertEquals("900", raw.get("tc"));

        ThreadAutomations read = store.read(GUILD);
        assertTrue(read.hashtagMentions().enabled());
        assertEquals(List.of("100", "300"), read.hashtagMentions().channelIds());
        assertEquals(List.of(new HashtagMapping("#arte", "501"), new HashtagMapping("#Comissão", "502")), read.hashtagMentions().mappings());
        assertEquals(List.of("900"), read.threadOwnerOnly().forumChannelIds());

        ThreadAutomations other = store.read(OTHER_GUILD);
        assertFalse(other.hashtagMentions().enabled());
        assertTrue(other.hashtagMentions().mappings().isEmpty());
    }

    @Test
    void readsLegacyRowsWrittenByCoddyCommands() {
        jdbc.update("INSERT INTO config_server_settings (server_guild_id) VALUES (?)", GUILD);
        jdbc.update("""
            UPDATE config_server_settings SET hashtag_role_mentions_enabled=1, hashtag_role_mentions_channel_ids=' 12, x,34',
              hashtag_role_mentions_map='{"#fanart": "55", "#bad": "abc"}', thread_owner_only_forum_channel_ids=''
            WHERE server_guild_id=?""", GUILD);
        ThreadAutomations read = store.read(GUILD);
        assertEquals(List.of("12", "34"), read.hashtagMentions().channelIds());
        assertEquals(List.of(new HashtagMapping("#fanart", "55")), read.hashtagMentions().mappings());
        assertNull(read.hashtagMentions().authorRoleId());
        assertTrue(read.threadOwnerOnly().forumChannelIds().isEmpty());
    }

    @Test
    void birthdayMessageUpdatesTheExistingRowAndIsBoundNotInterpolated() {
        assertNull(store.readBirthdayMessage(GUILD));
        store.writeBirthdayMessage(GUILD, "Parabéns, {users}! 🎂");
        String injection = "x'); DROP TABLE users; -- {users}";
        store.writeBirthdayMessage(GUILD, injection);
        assertEquals(injection, store.readBirthdayMessage(GUILD));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM discord_server_messages WHERE server_guild_id=?", Integer.class, GUILD));
        assertNull(store.readBirthdayMessage(OTHER_GUILD));
        store.writeBirthdayMessage(GUILD, null);
        assertNull(store.readBirthdayMessage(GUILD));
    }
}
