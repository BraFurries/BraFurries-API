package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.MemberDirectoryDtos.*;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** Every statement is bound to one Community. */
@Repository
public class MemberDirectoryRepository {
    private static final String ACTIVE_WARN =
        "EXISTS (SELECT 1 FROM user_warnings w WHERE w.user_id=u.id AND w.community_id=:community AND w.expired=0)";
    private static final String ACTIVE_BAN =
        "EXISTS (SELECT 1 FROM user_bans b WHERE b.user_id=u.id AND b.community_id=:community "
            + "AND b.revoked_at IS NULL AND (b.valid_until IS NULL OR b.valid_until>=:today))";
    private static final String MEMBER =
        "FROM users u WHERE EXISTS (SELECT 1 FROM user_community_status s "
            + "WHERE s.user_id=u.id AND s.community_id=:community)";
    private static final String TEXT_MATCH = " AND (u.display_name LIKE :text ESCAPE '!' "
        + "OR u.username LIKE :text ESCAPE '!' "
        + "OR CAST(u.id AS CHAR)=:exact "
        + "OR EXISTS (SELECT 1 FROM user_community_status s WHERE s.user_id=u.id "
        + "AND s.community_id=:community AND s.display_name LIKE :text ESCAPE '!') "
        + "OR EXISTS (SELECT 1 FROM user_discord d WHERE d.user_id=u.id AND (d.username LIKE :text ESCAPE '!' "
        + "OR d.display_name LIKE :text ESCAPE '!' OR CAST(d.discord_user_id AS CHAR)=:exact)) "
        + "OR EXISTS (SELECT 1 FROM user_telegram t WHERE t.user_id=u.id AND (t.username LIKE :text ESCAPE '!' "
        + "OR t.display_name LIKE :text ESCAPE '!' OR CAST(t.telegram_user_id AS CHAR)=:exact)))";

    public enum Filter { ALL, WARNED, BANNED }

    public record Counts(Integer userId, int activeWarnings, int totalWarnings, int activeBans, int totalBans) {}

    private final NamedParameterJdbcTemplate jdbc;

    public MemberDirectoryRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long count(Integer community, String search, Filter filter, LocalDate today) {
        return jdbc.queryForObject("SELECT COUNT(*) " + where(search, filter),
            params(community, search, today), Long.class);
    }

    public List<Integer> userIds(Integer community, String search, Filter filter, LocalDate today,
        long offset, int limit) {
        return jdbc.queryForList("SELECT u.id " + where(search, filter) + " ORDER BY u.id LIMIT :limit OFFSET :offset",
            params(community, search, today).addValue("limit", limit).addValue("offset", offset), Integer.class);
    }

    public List<Counts> counts(Integer community, List<Integer> userIds, LocalDate today) {
        return jdbc.query("SELECT u.id, "
            + "(SELECT COUNT(*) FROM user_warnings w WHERE w.user_id=u.id AND w.community_id=:community AND w.expired=0) aw, "
            + "(SELECT COUNT(*) FROM user_warnings w WHERE w.user_id=u.id AND w.community_id=:community) tw, "
            + "(SELECT COUNT(*) FROM user_bans b WHERE b.user_id=u.id AND b.community_id=:community "
            + "AND b.revoked_at IS NULL AND (b.valid_until IS NULL OR b.valid_until>=:today)) ab, "
            + "(SELECT COUNT(*) FROM user_bans b WHERE b.user_id=u.id AND b.community_id=:community) tb "
            + "FROM users u WHERE u.id IN (:ids)",
            params(community, null, today).addValue("ids", userIds),
            (row, index) -> new Counts(row.getInt("id"), row.getInt("aw"), row.getInt("tw"),
                row.getInt("ab"), row.getInt("tb")));
    }

    // Moderators shown by their name in this Community, never the platform account names.
    private static final String NAME_A = CommunityMemberIdentityResolver.displayNameSql("a.id", ":community");
    private static final String NAME_R = CommunityMemberIdentityResolver.displayNameSql("r.id", ":community");

    public List<ModerationRecord> moderation(Integer community, Integer user, LocalDate today) {
        return jdbc.query("SELECT * FROM ("
            + "SELECT w.id, 'warn' type, CASE WHEN w.expired=0 THEN 'active' ELSE 'expired' END status, w.date, "
            + "w.reason, NULL details, " + NAME_A + " applied_by, NULL can_appeal, "
            + "NULL valid_until, NULL registered_at, NULL revoked_at, NULL revoked_by, NULL revocation_reason "
            + "FROM user_warnings w LEFT JOIN users a ON a.id=w.applied_by "
            + "WHERE w.community_id=:community AND w.user_id=:user "
            + "UNION ALL "
            + "SELECT b.id, 'ban', CASE WHEN b.revoked_at IS NOT NULL THEN 'revoked' "
            + "WHEN b.valid_until IS NOT NULL AND b.valid_until<:today THEN 'expired' ELSE 'active' END, b.date, "
            + "b.reason, b.reason_details, " + NAME_A + ", IF(b.can_appeal=1,1,0), "
            + "b.valid_until, b.registered_at, b.revoked_at, " + NAME_R + ", b.revocation_reason "
            + "FROM user_bans b LEFT JOIN users a ON a.id=b.applied_by LEFT JOIN users r ON r.id=b.revoked_by "
            + "WHERE b.community_id=:community AND b.user_id=:user) records ORDER BY date DESC, type, id DESC",
            params(community, null, today).addValue("user", user),
            (row, index) -> new ModerationRecord(
                row.getInt("id"), row.getString("type"), row.getString("status"),
                row.getObject("date", LocalDate.class), row.getString("reason"), row.getString("details"),
                row.getString("applied_by"),
                row.getObject("can_appeal") == null ? null : row.getInt("can_appeal") == 1,
                row.getObject("valid_until", LocalDate.class), time(row, "registered_at"),
                time(row, "revoked_at"), row.getString("revoked_by"), row.getString("revocation_reason")));
    }

    public List<MembershipEvent> events(Integer community, Integer user) {
        return jdbc.query("SELECT event_type, network_type, source, occurred_at FROM community_network_member_events "
            + "WHERE community_id=:community AND user_id=:user ORDER BY occurred_at DESC, id DESC LIMIT 50",
            new MapSqlParameterSource("community", community).addValue("user", user),
            (row, index) -> new MembershipEvent(row.getString("event_type"), row.getString("network_type"),
                row.getString("source"), time(row, "occurred_at")));
    }

    public List<Application> applications(Integer community, Integer user) {
        return jdbc.query("SELECT a.id, p.title, a.status, a.submitted_at FROM recruitment_applications a "
            + "JOIN recruitment_processes p ON p.community_id=a.community_id AND p.id=a.process_id "
            + "WHERE a.community_id=:community AND a.candidate_user_id=:user ORDER BY a.submitted_at DESC, a.id DESC",
            new MapSqlParameterSource("community", community).addValue("user", user),
            (row, index) -> new Application(row.getLong("id"), row.getString("title"),
                row.getString("status"), time(row, "submitted_at")));
    }

    /** Callers must have already established that the user belongs to the Community. */
    public Birthday birthday(Integer community, Integer user) {
        var rows = jdbc.query("SELECT b.birth_date, b.`18_plus` adult, "
            + "(SELECT MAX(s.birthday_mentionable) FROM user_community_status s "
            + "WHERE s.community_id=:community AND s.user_id=:user) mentionable "
            + "FROM user_birthday b WHERE b.user_id=:user",
            new MapSqlParameterSource("community", community).addValue("user", user),
            (row, index) -> {
                LocalDate date = row.getObject("birth_date", LocalDate.class);
                boolean shared = row.getBoolean("mentionable");
                return new Birthday(shared ? date.getDayOfMonth() : null,
                    shared ? date.getMonthValue() : null, row.getBoolean("adult"));
            });
        return rows.size() == 1 ? rows.getFirst() : null;
    }

    private static String where(String search, Filter filter) {
        String sql = MEMBER;
        if (search != null) sql += TEXT_MATCH;
        if (filter == Filter.WARNED) sql += " AND " + ACTIVE_WARN;
        if (filter == Filter.BANNED) sql += " AND " + ACTIVE_BAN;
        return sql;
    }

    private static MapSqlParameterSource params(Integer community, String search, LocalDate today) {
        var params = new MapSqlParameterSource("community", community).addValue("today", today);
        if (search != null) {
            params.addValue("exact", search).addValue("text",
                "%" + search.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%");
        }
        return params;
    }

    private static LocalDateTime time(ResultSet row, String column) throws SQLException {
        return row.getObject(column, LocalDateTime.class);
    }
}
