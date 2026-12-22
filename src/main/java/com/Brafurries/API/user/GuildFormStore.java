package com.Brafurries.API.user;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

/**
 * SQL for forms and their responses. Every query people reach is scoped by guild_id.
 * Independent of the Portaria form_* tables.
 */
@Repository
public class GuildFormStore {
    private final JdbcTemplate jdbc;

    public GuildFormStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record FormWrite(String title, String description, String buttonLabel, long channelId, String channelName,
                            Long responsesChannelId, String responsesChannelName, boolean review, boolean notifyDecision,
                            Long approvedRoleId, String approvedRoleName, Long requiredRoleId, String requiredRoleName,
                            String submitLimit, Integer cooldownHours, Instant closesAt) {}
    public record FormRow(long id, long guildId, FormWrite data, String messageId, String status, String lastErrorCode,
                          String questionsJson, int responseCount, int pendingCount, String updatedByName) {}
    public record ResponseRow(long id, long formId, long guildId, String personName, String username,
                              String questionsJson, String answersJson, String status, String decisionReason,
                              String decidedByName, Instant decidedAt, String roleStatus, String noticeStatus,
                              String effectErrorCode, Instant createdAt) {}

    private static final String FORMS = """
        SELECT f.*,
            (SELECT v.questions_json FROM guild_form_versions v WHERE v.form_id=f.id ORDER BY v.number DESC LIMIT 1)
                AS questions_json,
            (SELECT COUNT(*) FROM guild_form_responses r WHERE r.form_id=f.id) AS response_count,
            (SELECT COUNT(*) FROM guild_form_responses r WHERE r.form_id=f.id AND r.status='PENDING') AS pending_count,
        """ + GuildMessageStore.personName("f.updated_by_user_id", "f.guild_id") + " AS updated_by_name FROM guild_forms f ";

    private static final String RESPONSES = "SELECT r.*,f.guild_id,v.questions_json,"
        + "(SELECT ud.username FROM user_discord ud WHERE ud.user_id=r.user_id LIMIT 1) AS username,"
        + GuildMessageStore.personName("r.user_id", "f.guild_id") + " AS person_name,"
        + GuildMessageStore.personName("r.decided_by_user_id", "f.guild_id") + " AS decided_by_name"
        + " FROM guild_form_responses r JOIN guild_forms f ON f.id=r.form_id"
        + " JOIN guild_form_versions v ON v.id=r.version_id AND v.form_id=r.form_id ";

    private static FormRow form(ResultSet row, int index) throws SQLException {
        return new FormRow(row.getLong("id"), row.getLong("guild_id"), new FormWrite(
                row.getString("title"), row.getString("description"), row.getString("button_label"),
                row.getLong("channel_id"), row.getString("channel_name"), row.getObject("responses_channel_id", Long.class),
                row.getString("responses_channel_name"), row.getBoolean("review"), row.getBoolean("notify_decision"),
                row.getObject("approved_role_id", Long.class), row.getString("approved_role_name"),
                row.getObject("required_role_id", Long.class), row.getString("required_role_name"),
                row.getString("submit_limit"), row.getObject("cooldown_hours", Integer.class), UtcTime.read(row, "closes_at")),
            row.getString("message_id"), row.getString("status"), row.getString("last_error_code"),
            row.getString("questions_json"), row.getInt("response_count"), row.getInt("pending_count"),
            row.getString("updated_by_name"));
    }

    private static ResponseRow response(ResultSet row, int index) throws SQLException {
        return new ResponseRow(row.getLong("id"), row.getLong("form_id"), row.getLong("guild_id"),
            row.getString("person_name"), row.getString("username"), row.getString("questions_json"),
            row.getString("answers_json"), row.getString("status"), row.getString("decision_reason"),
            row.getString("decided_by_name"), UtcTime.read(row, "decided_at"), row.getString("role_status"),
            row.getString("notice_status"), row.getString("effect_error_code"), UtcTime.read(row, "created_at"));
    }

    // Forms

    public List<FormRow> list(long guildId) {
        return jdbc.query(FORMS + "WHERE f.guild_id=? AND f.archived_at IS NULL ORDER BY f.id DESC", GuildFormStore::form, guildId);
    }

    public Optional<FormRow> find(long guildId, long id) {
        return jdbc.query(FORMS + "WHERE f.guild_id=? AND f.id=? AND f.archived_at IS NULL", GuildFormStore::form, guildId, id)
            .stream().findFirst();
    }

    public int count(long guildId) {
        return Objects.requireNonNull(jdbc.queryForObject(
            "SELECT COUNT(*) FROM guild_forms WHERE guild_id=? AND archived_at IS NULL", Integer.class, guildId));
    }

    public long create(long guildId, FormWrite data, int userId, Instant now) {
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        Object[] values = {guildId, data.title(), data.description(), data.buttonLabel(), data.channelId(), data.channelName(),
            data.responsesChannelId(), data.responsesChannelName(), data.review(), data.notifyDecision(),
            data.approvedRoleId(), data.approvedRoleName(), data.requiredRoleId(), data.requiredRoleName(),
            data.submitLimit(), data.cooldownHours(), UtcTime.toColumn(data.closesAt()), userId, userId,
            UtcTime.toColumn(now), UtcTime.toColumn(now)};
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO guild_forms
                    (guild_id,title,description,button_label,channel_id,channel_name,responses_channel_id,
                     responses_channel_name,review,notify_decision,approved_role_id,approved_role_name,required_role_id,
                     required_role_name,submit_limit,cooldown_hours,closes_at,created_by_user_id,updated_by_user_id,
                     created_at,updated_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, Statement.RETURN_GENERATED_KEYS);
            for (int i = 0; i < values.length; i++) statement.setObject(i + 1, values[i]);
            return statement;
        }, keys);
        return Objects.requireNonNull(keys.getKey()).longValue();
    }

    /** The channel only changes while nothing is published in it. */
    public boolean update(long guildId, long id, FormWrite data, int userId, Instant now) {
        return jdbc.update("""
            UPDATE guild_forms
            SET title=?,description=?,button_label=?,channel_id=?,channel_name=?,responses_channel_id=?,
                responses_channel_name=?,review=?,notify_decision=?,approved_role_id=?,approved_role_name=?,
                required_role_id=?,required_role_name=?,submit_limit=?,cooldown_hours=?,closes_at=?,
                updated_by_user_id=?,updated_at=?
            WHERE guild_id=? AND id=? AND archived_at IS NULL AND status<>'PUBLISHING' AND (message_id IS NULL OR channel_id=?)
            """, data.title(), data.description(), data.buttonLabel(), data.channelId(), data.channelName(),
            data.responsesChannelId(), data.responsesChannelName(), data.review(), data.notifyDecision(),
            data.approvedRoleId(), data.approvedRoleName(), data.requiredRoleId(), data.requiredRoleName(),
            data.submitLimit(), data.cooldownHours(), UtcTime.toColumn(data.closesAt()), userId, UtcTime.toColumn(now),
            guildId, id, data.channelId()) == 1;
    }

    /** Must run in the transaction that wrote the form, whose row lock orders the numbers. */
    public void addVersion(long id, String questionsJson, int userId, Instant now) {
        jdbc.update("""
            INSERT INTO guild_form_versions (form_id,number,questions_json,created_by_user_id,created_at)
            SELECT ?,COALESCE(MAX(number),0)+1,?,?,? FROM guild_form_versions WHERE form_id=?
            """, id, questionsJson, userId, UtcTime.toColumn(now), id);
    }

    public boolean startPublishing(long guildId, long id, Instant now) {
        return jdbc.update("""
            UPDATE guild_forms SET status='PUBLISHING',updated_at=?
            WHERE guild_id=? AND id=? AND archived_at IS NULL AND status<>'PUBLISHING'
            """, UtcTime.toColumn(now), guildId, id) == 1;
    }

    public boolean published(long id, long messageId, Instant now) {
        return jdbc.update("""
            UPDATE guild_forms SET status='OPEN',message_id=?,last_error_code=NULL,updated_at=? WHERE id=? AND status='PUBLISHING'
            """, messageId, UtcTime.toColumn(now), id) == 1;
    }

    public void publishingFailed(long id, String previousStatus, String code, Instant now) {
        jdbc.update("UPDATE guild_forms SET status=?,last_error_code=?,updated_at=? WHERE id=? AND status='PUBLISHING'",
            previousStatus, code, UtcTime.toColumn(now), id);
    }

    public boolean close(long guildId, long id, Instant now) {
        return jdbc.update("UPDATE guild_forms SET status='CLOSED',updated_at=? WHERE guild_id=? AND id=? AND status='OPEN'",
            UtcTime.toColumn(now), guildId, id) == 1;
    }

    public boolean archive(long guildId, long id, Instant now) {
        return jdbc.update("""
            UPDATE guild_forms SET status='CLOSED',archived_at=?,updated_at=?
            WHERE guild_id=? AND id=? AND archived_at IS NULL AND status<>'PUBLISHING'
            """, UtcTime.toColumn(now), UtcTime.toColumn(now), guildId, id) == 1;
    }

    public void reportProblem(long id, String code, Instant now) {
        jdbc.update("UPDATE guild_forms SET last_error_code=?,updated_at=? WHERE id=?", code, UtcTime.toColumn(now), id);
    }

    /** Past the deadline by the database clock, the one that already refuses responses. */
    public List<FormRow> expired(int limit) {
        return jdbc.query(FORMS + """
            WHERE f.status='OPEN' AND f.archived_at IS NULL AND f.closes_at<=UTC_TIMESTAMP(6) ORDER BY f.closes_at,f.id LIMIT ?
            """, GuildFormStore::form, limit);
    }

    /** A process that stopped midway leaves an unknown Discord outcome. */
    public void expireStale(Duration age, Instant now) {
        Object before = UtcTime.toColumn(now.minus(age));
        jdbc.update("""
            UPDATE guild_forms
            SET status=CASE WHEN message_id IS NULL THEN 'DRAFT' ELSE 'CLOSED' END,last_error_code='discord_uncertain',updated_at=?
            WHERE status='PUBLISHING' AND updated_at<?
            """, UtcTime.toColumn(now), before);
        jdbc.update("""
            UPDATE guild_form_responses SET notice_status='UNCONFIRMED',effect_error_code='discord_uncertain',updated_at=?
            WHERE notice_status='SENDING' AND updated_at<?
            """, UtcTime.toColumn(now), before);
    }

    // Responses

    public List<ResponseRow> responses(long guildId, long formId, String status, Long before, int limit) {
        return jdbc.query(RESPONSES + """
            WHERE f.guild_id=? AND f.archived_at IS NULL AND r.form_id=? AND (? IS NULL OR r.status=?) AND (? IS NULL OR r.id<?)
            ORDER BY r.id DESC LIMIT ?
            """, GuildFormStore::response, guildId, formId, status, status, before, before, limit);
    }

    public Optional<ResponseRow> findResponse(long guildId, long formId, long id) {
        return jdbc.query(RESPONSES + "WHERE f.guild_id=? AND f.archived_at IS NULL AND r.form_id=? AND r.id=?",
            GuildFormStore::response, guildId, formId, id).stream().findFirst();
    }

    /** Decided once: whoever arrives second changes nothing. */
    public boolean decide(long formId, long id, boolean approve, String reason, boolean giveRole, boolean notify,
                          int userId, Instant now) {
        return jdbc.update("""
            UPDATE guild_form_responses
            SET status=?,decision_reason=?,decided_by_user_id=?,decided_at=?,role_status=?,notice_status=?,updated_at=?
            WHERE form_id=? AND id=? AND status='PENDING'
            """, approve ? "APPROVED" : "REJECTED", reason, userId, UtcTime.toColumn(now), giveRole ? "PENDING" : "NONE",
            notify ? "PENDING" : "NONE", UtcTime.toColumn(now), formId, id) == 1;
    }

    public boolean retryRole(long formId, long id, Instant now) {
        return jdbc.update("""
            UPDATE guild_form_responses SET role_status='PENDING',effect_error_code=NULL,updated_at=?
            WHERE form_id=? AND id=? AND status='APPROVED' AND role_status='FAILED'
            """, UtcTime.toColumn(now), formId, id) == 1;
    }

    public List<ResponseRow> pendingEffects(int limit) {
        return jdbc.query(RESPONSES + """
            WHERE r.role_status='PENDING' OR r.notice_status='PENDING' ORDER BY r.updated_at,r.id LIMIT ?
            """, GuildFormStore::response, limit);
    }

    public void roleSettled(long id, String status, String code, Instant now) {
        jdbc.update("""
            UPDATE guild_form_responses SET role_status=?,effect_error_code=COALESCE(?,effect_error_code),updated_at=?
            WHERE id=? AND role_status='PENDING'
            """, status, code, UtcTime.toColumn(now), id);
    }

    public boolean claimNotice(long id, Instant now) {
        return jdbc.update("UPDATE guild_form_responses SET notice_status='SENDING',updated_at=? WHERE id=? AND notice_status='PENDING'",
            UtcTime.toColumn(now), id) == 1;
    }

    public void noticeSettled(long id, String status, String code, Instant now) {
        jdbc.update("""
            UPDATE guild_form_responses SET notice_status=?,effect_error_code=COALESCE(effect_error_code,?),updated_at=?
            WHERE id=? AND notice_status='SENDING'
            """, status, code, UtcTime.toColumn(now), id);
    }
}
