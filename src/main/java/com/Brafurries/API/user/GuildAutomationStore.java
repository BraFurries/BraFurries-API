package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.GuildAutomationDtos.*;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Same storage Coddy reads (core/database.py): channel lists as comma-separated
 * snowflakes, the hashtag map as JSON {"#tag": roleId}, the birthday text in
 * discord_server_messages.birthday. Values are always bound parameters.
 */
@Repository
public class GuildAutomationStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper = new ObjectMapper();

    public GuildAutomationStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public ThreadAutomations read(long guildId) {
        jdbc.update("INSERT IGNORE INTO config_server_settings (server_guild_id) VALUES (?)", guildId);
        return jdbc.query("""
            SELECT hashtag_role_mentions_enabled, hashtag_role_mentions_channel_ids,
                   hashtag_role_mentions_author_role_id, hashtag_role_mentions_map,
                   thread_owner_only_enabled, thread_owner_only_forum_channel_ids
            FROM config_server_settings WHERE server_guild_id = ?
            """, rs -> {
            if (!rs.next()) return new ThreadAutomations(
                new HashtagMentions(false, List.of(), null, List.of()), new ThreadOwnerOnly(false, List.of()));
            Object author = rs.getObject(3);
            return new ThreadAutomations(
                new HashtagMentions(rs.getBoolean(1), ids(rs.getString(2)),
                    author == null || "0".equals(author.toString()) ? null : author.toString(), mappings(rs.getString(4))),
                new ThreadOwnerOnly(rs.getBoolean(5), ids(rs.getString(6))));
        }, guildId);
    }

    @Transactional
    public void write(long guildId, ThreadAutomationsRequest request) {
        jdbc.update("INSERT IGNORE INTO config_server_settings (server_guild_id) VALUES (?)", guildId);
        HashtagMentionsRequest hashtags = request.hashtagMentions();
        Map<String, Long> map = new LinkedHashMap<>();
        for (HashtagMapping mapping : hashtags.mappings()) map.put(normalizeHashtag(mapping.hashtag()), Long.parseLong(mapping.roleId()));
        String json;
        try {
            json = mapper.writeValueAsString(map);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(exception);
        }
        jdbc.update("""
            UPDATE config_server_settings SET
              hashtag_role_mentions_enabled=?, hashtag_role_mentions_channel_ids=?,
              hashtag_role_mentions_author_role_id=?, hashtag_role_mentions_map=?,
              thread_owner_only_enabled=?, thread_owner_only_forum_channel_ids=?
            WHERE server_guild_id=?
            """, hashtags.enabled(), csv(hashtags.channelIds()),
            hashtags.authorRoleId() == null || hashtags.authorRoleId().isBlank() ? null : Long.parseLong(hashtags.authorRoleId()),
            json, request.threadOwnerOnly().enabled(), csv(request.threadOwnerOnly().forumChannelIds()), guildId);
    }

    public String readBirthdayMessage(long guildId) {
        List<String> rows = jdbc.query(
            "SELECT birthday FROM discord_server_messages WHERE server_guild_id = ? ORDER BY id LIMIT 1",
            (rs, row) -> rs.getString(1), guildId);
        return rows.isEmpty() || rows.getFirst() == null || rows.getFirst().isBlank() ? null : rows.getFirst();
    }

    @Transactional
    public void writeBirthdayMessage(long guildId, String message) {
        // discord_server_messages has no unique key per guild: update the existing row or insert one.
        List<Integer> ids = jdbc.query(
            "SELECT id FROM discord_server_messages WHERE server_guild_id = ? ORDER BY id LIMIT 1 FOR UPDATE",
            (rs, row) -> rs.getInt(1), guildId);
        if (ids.isEmpty()) {
            jdbc.update("INSERT INTO discord_server_messages (server_guild_id, birthday) VALUES (?, ?)", guildId, message);
        } else {
            jdbc.update("UPDATE discord_server_messages SET birthday = ? WHERE id = ?", message, ids.getFirst());
        }
    }

    static String normalizeHashtag(String hashtag) {
        String value = hashtag.trim();
        return value.startsWith("#") ? value : "#" + value;
    }

    private static String csv(List<String> ids) {
        return String.join(",", ids.stream().map(Long::parseLong).distinct().sorted().map(String::valueOf).toList());
    }

    private static List<String> ids(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        return Arrays.stream(raw.split(",")).map(String::trim).filter(value -> value.matches("[1-9]\\d*")).distinct().toList();
    }

    private List<HashtagMapping> mappings(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        try {
            Map<String, Object> map = mapper.readValue(raw, new TypeReference<LinkedHashMap<String, Object>>() {});
            List<HashtagMapping> result = new ArrayList<>();
            map.forEach((hashtag, roleId) -> {
                if (hashtag != null && !hashtag.isBlank() && roleId != null && roleId.toString().matches("[1-9]\\d*"))
                    result.add(new HashtagMapping(hashtag, roleId.toString()));
            });
            return result;
        } catch (JsonProcessingException exception) {
            return List.of(); // same as Coddy: unreadable legacy JSON means "no mappings"
        }
    }
}
