package com.Brafurries.API.user;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class ThemeScheduleStore {
    private static final String OPEN = "('SCHEDULED','APPLIED','PAUSED')";
    private static final String SELECT = """
        SELECT s.*,t.name AS theme_name,
               (SELECT COALESCE(NULLIF(ucs.display_name,''),NULLIF(ud.display_name,''),ud.username,u.display_name)
                FROM users u
                LEFT JOIN user_discord ud ON ud.user_id=u.id
                LEFT JOIN community_discord cd ON cd.guild_id=s.guild_id
                LEFT JOIN user_community_status ucs ON ucs.user_id=u.id AND ucs.community_id=cd.community_id
                WHERE u.id=s.owner_user_id LIMIT 1) AS owner_name
        FROM discord_theme_schedules s
        JOIN discord_themes t ON t.guild_id=s.guild_id AND t.id=s.theme_id
        """;

    private final JdbcTemplate jdbc;

    public ThemeScheduleStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record ThemeScheduleRow(long id, long guildId, long themeId, String themeName, Instant applyAt,
                                   Instant restoreAt, Long applicationId, String status, String lastErrorCode,
                                   Integer ownerUserId, String ownerName) {}

    private static ThemeScheduleRow map(ResultSet row, int index) throws SQLException {
        long application = row.getLong("application_id");
        Long applicationId = row.wasNull() ? null : application;
        int owner = row.getInt("owner_user_id");
        Integer ownerId = row.wasNull() ? null : owner;
        return new ThemeScheduleRow(row.getLong("id"), row.getLong("guild_id"), row.getLong("theme_id"),
            row.getString("theme_name"), UtcTime.read(row, "apply_at"), UtcTime.read(row, "restore_at"),
            applicationId, row.getString("status"), row.getString("last_error_code"), ownerId,
            row.getString("owner_name"));
    }

    /** Serializes changes to the programming of one guild. Requires a transaction. */
    public void lockGuild(long guildId) {
        jdbc.queryForList("SELECT id FROM community_discord WHERE guild_id=? FOR UPDATE", guildId);
    }

    public List<ThemeScheduleRow> open(long guildId) {
        return jdbc.query(SELECT + "WHERE s.guild_id=? AND s.status IN " + OPEN
            + " ORDER BY COALESCE(s.apply_at,s.restore_at),s.id", ThemeScheduleStore::map, guildId);
    }

    public List<ThemeScheduleRow> recentlyClosed(long guildId) {
        return jdbc.query(SELECT + "WHERE s.guild_id=? AND s.status NOT IN " + OPEN
            + " ORDER BY s.updated_at DESC,s.id DESC LIMIT 5", ThemeScheduleStore::map, guildId);
    }

    public Optional<ThemeScheduleRow> find(long guildId, long id) {
        return jdbc.query(SELECT + "WHERE s.guild_id=? AND s.id=?", ThemeScheduleStore::map, guildId, id)
            .stream().findFirst();
    }

    /** Applied themes come first, so a return frees the guild for the next application. */
    public List<ThemeScheduleRow> actionable(Instant now) {
        return jdbc.query(SELECT + """
            WHERE s.status='APPLIED' OR (s.status='SCHEDULED' AND s.apply_at<=?)
            ORDER BY FIELD(s.status,'APPLIED','SCHEDULED'),s.apply_at,s.id
            LIMIT 200
            """, ThemeScheduleStore::map, UtcTime.toColumn(now));
    }

    public long create(long guildId, long themeId, Instant applyAt, Instant restoreAt, Long applicationId,
                       int ownerId, Instant now) {
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO discord_theme_schedules
                    (guild_id,theme_id,apply_at,restore_at,application_id,status,owner_user_id,created_at,updated_at)
                VALUES (?,?,?,?,?,?,?,?,?)
                """, Statement.RETURN_GENERATED_KEYS);
            Object[] values = {guildId, themeId, UtcTime.toColumn(applyAt), UtcTime.toColumn(restoreAt),
                applicationId, applicationId == null ? "SCHEDULED" : "APPLIED", ownerId,
                UtcTime.toColumn(now), UtcTime.toColumn(now)};
            for (int i = 0; i < values.length; i++) statement.setObject(i + 1, values[i]);
            return statement;
        }, keys);
        return Objects.requireNonNull(keys.getKey()).longValue();
    }

    /** @return false when a person changed the schedule meanwhile; their decision stands. */
    public boolean move(ThemeScheduleRow schedule, String status, Long applicationId, String code, Instant now) {
        return jdbc.update("""
            UPDATE discord_theme_schedules
            SET status=?,application_id=COALESCE(?,application_id),last_error_code=?,updated_at=?
            WHERE id=? AND guild_id=? AND status=?
            """, status, applicationId, code, UtcTime.toColumn(now), schedule.id(), schedule.guildId(),
            schedule.status()) == 1;
    }

    public boolean resume(long guildId, long id, int ownerId, Instant now) {
        return jdbc.update("""
            UPDATE discord_theme_schedules
            SET status=CASE WHEN application_id IS NULL THEN 'SCHEDULED' ELSE 'APPLIED' END,
                last_error_code=NULL,owner_user_id=?,updated_at=?
            WHERE guild_id=? AND id=? AND status='PAUSED'
            """, ownerId, UtcTime.toColumn(now), guildId, id) == 1;
    }
}
