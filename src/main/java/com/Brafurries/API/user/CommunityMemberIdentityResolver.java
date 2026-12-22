package com.Brafurries.API.user;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * How a person is shown inside a Community: their name in that Community and their
 * network identity, never the platform account fields unless nothing else exists.
 *
 * <ul>
 *   <li>display name: Community name (e.g. guild nickname) → Discord display name →
 *       Discord username → Telegram display name → Telegram username → platform display
 *       name → platform username → "Membro {id}"</li>
 *   <li>username: Discord username → Telegram username → platform username</li>
 * </ul>
 * With several legacy accounts on one user the oldest one is shown (display only; never
 * used for permissions).
 */
@Component
public class CommunityMemberIdentityResolver {
    public record Identity(Integer userId, String displayName, String username, String discordUserId) { }

    private final NamedParameterJdbcTemplate jdbc;

    public CommunityMemberIdentityResolver(JdbcTemplate jdbc) {
        this.jdbc = new NamedParameterJdbcTemplate(jdbc);
    }

    public Identity resolve(Integer communityId, Integer userId) {
        if (userId == null) return null;
        return resolve(communityId, List.of(userId)).get(userId);
    }

    /** Every requested user present in {@code users} gets an entry; community may be null. */
    public Map<Integer, Identity> resolve(Integer communityId, Collection<Integer> userIds) {
        Map<Integer, Identity> result = new HashMap<>();
        List<Integer> ids = userIds == null ? List.of()
            : userIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) return result;
        var params = new MapSqlParameterSource("ids", ids).addValue("community", communityId);
        jdbc.query("""
                SELECT u.id, u.display_name, u.username,
                       (SELECT ucs.display_name FROM user_community_status ucs
                         WHERE ucs.user_id=u.id AND ucs.community_id=:community
                         ORDER BY ucs.id LIMIT 1) AS community_name,
                       d.discord_user_id, d.username AS discord_username, d.display_name AS discord_name,
                       t.username AS telegram_username, t.display_name AS telegram_name
                FROM users u
                LEFT JOIN user_discord d ON d.id=(
                    SELECT MIN(x.id) FROM user_discord x WHERE x.user_id=u.id AND x.discord_user_id>0)
                LEFT JOIN user_telegram t ON t.id=(
                    SELECT MIN(y.id) FROM user_telegram y WHERE y.user_id=u.id)
                WHERE u.id IN (:ids)
                """, params, rs -> {
            int id = rs.getInt("id");
            long discordId = rs.getLong("discord_user_id");
            String discordUserId = rs.wasNull() || discordId <= 0 ? null : String.valueOf(discordId);
            String username = firstText(rs.getString("discord_username"), rs.getString("telegram_username"),
                rs.getString("username"));
            String displayName = firstText(rs.getString("community_name"), rs.getString("discord_name"),
                rs.getString("discord_username"), rs.getString("telegram_name"), rs.getString("telegram_username"),
                rs.getString("display_name"), rs.getString("username"));
            result.put(id, new Identity(id, displayName == null ? "Membro " + id : displayName, username, discordUserId));
        });
        return result;
    }

    /** Display name for one user, or {@code fallback} when the user does not exist. */
    public String displayName(Integer communityId, Integer userId, String fallback) {
        Identity identity = resolve(communityId, userId);
        return identity == null ? fallback : identity.displayName();
    }

    /**
     * SQL expression with the same display-name priority, for queries that build names in SQL.
     * {@code userId} is a SQL expression for users.id (e.g. "a.id"); {@code community} a bind
     * marker or expression for the Community id (e.g. ":community" or "?"). NULL when no user.
     */
    public static String displayNameSql(String userId, String community) {
        return "COALESCE("
            + "(SELECT NULLIF(TRIM(m.display_name),'') FROM user_community_status m"
            + " WHERE m.user_id=" + userId + " AND m.community_id=" + community + " ORDER BY m.id LIMIT 1),"
            + "(SELECT COALESCE(NULLIF(TRIM(d.display_name),''),NULLIF(TRIM(d.username),'')) FROM user_discord d"
            + " WHERE d.user_id=" + userId + " AND d.discord_user_id>0 ORDER BY d.id LIMIT 1),"
            + "(SELECT COALESCE(NULLIF(TRIM(t.display_name),''),NULLIF(TRIM(t.username),'')) FROM user_telegram t"
            + " WHERE t.user_id=" + userId + " ORDER BY t.id LIMIT 1),"
            + "(SELECT COALESCE(NULLIF(TRIM(p.display_name),''),NULLIF(TRIM(p.username),'')) FROM users p"
            + " WHERE p.id=" + userId + "))";
    }

    /** SQL expression for the username shown in Community screens (Discord first). */
    public static String usernameSql(String userId) {
        return "COALESCE("
            + "(SELECT NULLIF(TRIM(d.username),'') FROM user_discord d"
            + " WHERE d.user_id=" + userId + " AND d.discord_user_id>0 ORDER BY d.id LIMIT 1),"
            + "(SELECT NULLIF(TRIM(t.username),'') FROM user_telegram t WHERE t.user_id=" + userId
            + " ORDER BY t.id LIMIT 1),"
            + "(SELECT NULLIF(TRIM(p.username),'') FROM users p WHERE p.id=" + userId + "))";
    }

    static String firstText(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) return value.trim();
        }
        return null;
    }
}
