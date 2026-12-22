package com.Brafurries.API.user;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** SQL for templates, schedules and deliveries. Every guild-facing query is scoped by guild_id. */
@Repository
public class GuildMessageStore {
    private final JdbcTemplate jdbc;

    public GuildMessageStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record TemplateRow(long id, String name, String messageJson, Instant updatedAt) {}
    public record ScheduleWrite(String name, long webhookId, String channelName, String messageJson,
                                MessageRecurrence recurrence) {}
    public record ScheduleRow(long id, long guildId, String name, long webhookId, String channelName,
                              String messageJson, MessageRecurrence recurrence, String status, Instant nextRunAt,
                              String lastErrorCode, Integer ownerUserId, long version, String ownerName) {}
    public record DeliveryRow(long id, Long scheduleId, String label, String channelId, String messageId,
                              String status, String errorCode, Instant createdAt, String actorName) {}

    // The name shown is the one the person has in this Community, then the Discord one.
    private static String personName(String userColumn, String guildColumn) {
        return """
            (SELECT COALESCE(NULLIF(ucs.display_name,''),NULLIF(ud.display_name,''),ud.username,u.display_name)
             FROM users u
             LEFT JOIN user_discord ud ON ud.user_id=u.id
             LEFT JOIN community_discord cd ON cd.guild_id=%s
             LEFT JOIN user_community_status ucs ON ucs.user_id=u.id AND ucs.community_id=cd.community_id
             WHERE u.id=%s LIMIT 1)""".formatted(guildColumn, userColumn);
    }

    private long insert(String sql, Object... values) {
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            for (int i = 0; i < values.length; i++) statement.setObject(i + 1, values[i]);
            return statement;
        }, keys);
        return Objects.requireNonNull(keys.getKey()).longValue();
    }

    private int count(String table, long guildId, String extra) {
        return Objects.requireNonNull(jdbc.queryForObject(
            "SELECT COUNT(*) FROM " + table + " WHERE guild_id=?" + extra, Integer.class, guildId));
    }

    // Templates

    public List<TemplateRow> templates(long guildId) {
        return jdbc.query("SELECT * FROM guild_message_templates WHERE guild_id=? ORDER BY name,id",
            (row, index) -> new TemplateRow(row.getLong("id"), row.getString("name"),
                row.getString("message_json"), UtcTime.read(row, "updated_at")), guildId);
    }

    public int countTemplates(long guildId) {
        return count("guild_message_templates", guildId, "");
    }

    public long createTemplate(long guildId, String name, String messageJson, int userId, Instant now) {
        return insert("""
            INSERT INTO guild_message_templates (guild_id,name,message_json,updated_by_user_id,created_at,updated_at)
            VALUES (?,?,?,?,?,?)
            """, guildId, name, messageJson, userId, UtcTime.toColumn(now), UtcTime.toColumn(now));
    }

    public boolean updateTemplate(long guildId, long id, String name, String messageJson, int userId, Instant now) {
        return jdbc.update("""
            UPDATE guild_message_templates SET name=?,message_json=?,updated_by_user_id=?,updated_at=?
            WHERE guild_id=? AND id=?
            """, name, messageJson, userId, UtcTime.toColumn(now), guildId, id) == 1;
    }

    public boolean deleteTemplate(long guildId, long id) {
        return jdbc.update("DELETE FROM guild_message_templates WHERE guild_id=? AND id=?", guildId, id) == 1;
    }

    // Schedules

    private static ScheduleRow schedule(ResultSet row, int index) throws SQLException {
        MessageRecurrence recurrence = new MessageRecurrence(
            row.getString("recurrence"), ZoneId.of(row.getString("time_zone")),
            row.getObject("local_date", LocalDate.class), row.getObject("local_time", LocalTime.class),
            integer(row, "weekdays"), integer(row, "day_of_month"));
        return new ScheduleRow(row.getLong("id"), row.getLong("guild_id"), row.getString("name"),
            row.getLong("webhook_id"), row.getString("channel_name"), row.getString("message_json"), recurrence,
            row.getString("status"), UtcTime.read(row, "next_run_at"), row.getString("last_error_code"),
            integer(row, "owner_user_id"), row.getLong("version"), row.getString("owner_name"));
    }

    private static Integer integer(ResultSet row, String column) throws SQLException {
        int value = row.getInt(column);
        return row.wasNull() ? null : value;
    }

    private static final String SCHEDULES = "SELECT s.*," + personName("s.owner_user_id", "s.guild_id")
        + " AS owner_name FROM guild_message_schedules s ";

    /** Everything still pending, plus the most recent finished ones. */
    public List<ScheduleRow> schedules(long guildId) {
        return jdbc.query(SCHEDULES + """
            WHERE s.guild_id=?
            ORDER BY FIELD(s.status,'PAUSED','ACTIVE','COMPLETED'),
                     CASE WHEN s.status='COMPLETED' THEN -s.id ELSE 0 END,s.next_run_at,s.id
            LIMIT 70
            """, GuildMessageStore::schedule, guildId);
    }

    public Optional<ScheduleRow> findSchedule(long guildId, long id) {
        return jdbc.query(SCHEDULES + "WHERE s.guild_id=? AND s.id=?", GuildMessageStore::schedule, guildId, id)
            .stream().findFirst();
    }

    public int countOpenSchedules(long guildId) {
        return count("guild_message_schedules", guildId, " AND status<>'COMPLETED'");
    }

    public List<ScheduleRow> dueSchedules(Instant now, int limit) {
        return jdbc.query(SCHEDULES + "WHERE s.status='ACTIVE' AND s.next_run_at<=? ORDER BY s.next_run_at,s.id LIMIT ?",
            GuildMessageStore::schedule, UtcTime.toColumn(now), limit);
    }

    public long createSchedule(long guildId, ScheduleWrite write, Instant nextRunAt, int ownerId, Instant now) {
        MessageRecurrence rule = write.recurrence();
        return insert("""
            INSERT INTO guild_message_schedules
                (guild_id,name,webhook_id,channel_name,message_json,recurrence,time_zone,local_date,local_time,
                 weekdays,day_of_month,status,next_run_at,owner_user_id,created_at,updated_at)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,'ACTIVE',?,?,?,?)
            """, guildId, write.name(), write.webhookId(), write.channelName(), write.messageJson(),
            rule.type(), rule.zone().getId(), rule.date(), rule.time(), rule.weekdays(), rule.dayOfMonth(),
            UtcTime.toColumn(nextRunAt), ownerId, UtcTime.toColumn(now), UtcTime.toColumn(now));
    }

    /** Saving always reactivates the schedule under the person who saved it. */
    public boolean updateSchedule(long guildId, long id, ScheduleWrite write, Instant nextRunAt, int ownerId, Instant now) {
        MessageRecurrence rule = write.recurrence();
        return jdbc.update("""
            UPDATE guild_message_schedules
            SET name=?,webhook_id=?,channel_name=?,message_json=?,recurrence=?,time_zone=?,local_date=?,local_time=?,
                weekdays=?,day_of_month=?,status='ACTIVE',next_run_at=?,last_error_code=NULL,owner_user_id=?,
                version=version+1,updated_at=?
            WHERE guild_id=? AND id=?
            """, write.name(), write.webhookId(), write.channelName(), write.messageJson(),
            rule.type(), rule.zone().getId(), rule.date(), rule.time(), rule.weekdays(), rule.dayOfMonth(),
            UtcTime.toColumn(nextRunAt), ownerId, UtcTime.toColumn(now), guildId, id) == 1;
    }

    public boolean pause(long guildId, long id, Instant now) {
        return jdbc.update("""
            UPDATE guild_message_schedules SET status='PAUSED',last_error_code=NULL,version=version+1,updated_at=?
            WHERE guild_id=? AND id=? AND status='ACTIVE'
            """, UtcTime.toColumn(now), guildId, id) == 1;
    }

    public boolean resume(long guildId, long id, Instant nextRunAt, int ownerId, Instant now) {
        return jdbc.update("""
            UPDATE guild_message_schedules
            SET status='ACTIVE',next_run_at=?,last_error_code=NULL,owner_user_id=?,version=version+1,updated_at=?
            WHERE guild_id=? AND id=? AND status='PAUSED'
            """, UtcTime.toColumn(nextRunAt), ownerId, UtcTime.toColumn(now), guildId, id) == 1;
    }

    public boolean deleteSchedule(long guildId, long id) {
        return jdbc.update("DELETE FROM guild_message_schedules WHERE guild_id=? AND id=?", guildId, id) == 1;
    }

    /** Records a problem found at the given version; an edit made in between wins. */
    public void reportProblem(ScheduleRow schedule, long version, String code, boolean pause, Instant now) {
        jdbc.update("""
            UPDATE guild_message_schedules
            SET last_error_code=?,status=CASE WHEN ? THEN 'PAUSED' ELSE status END,version=version+1,updated_at=?
            WHERE id=? AND version=?
            """, code, pause, UtcTime.toColumn(now), schedule.id(), version);
    }

    /**
     * Moves the schedule past this occurrence and records the attempt, atomically and before Discord
     * is called. Empty when someone else claimed or changed it; otherwise the schedule is now at
     * version + 1 and the occurrence can never be sent again.
     */
    @Transactional
    public Optional<Long> claimOccurrence(ScheduleRow schedule, Instant nextRunAt, String deliveryStatus,
                                          String errorCode, Instant now) {
        int claimed = jdbc.update("""
            UPDATE guild_message_schedules
            SET next_run_at=?,status=?,last_error_code=?,version=version+1,updated_at=?
            WHERE id=? AND version=? AND status='ACTIVE'
            """, UtcTime.toColumn(nextRunAt), nextRunAt == null ? "COMPLETED" : "ACTIVE", errorCode,
            UtcTime.toColumn(now), schedule.id(), schedule.version());
        if (claimed != 1) return Optional.empty();
        return Optional.of(startDelivery(schedule.guildId(), schedule.id(), schedule.nextRunAt(), schedule.name(),
            schedule.webhookId(), schedule.ownerUserId(), deliveryStatus, errorCode, now));
    }

    // Deliveries

    public long startDelivery(long guildId, Long scheduleId, Instant scheduledFor, String label, long webhookId,
                              Integer actorId, String status, String errorCode, Instant now) {
        return insert("""
            INSERT INTO guild_message_deliveries
                (guild_id,schedule_id,scheduled_for,label,webhook_id,actor_user_id,status,error_code,created_at)
            VALUES (?,?,?,?,?,?,?,?,?)
            """, guildId, scheduleId, UtcTime.toColumn(scheduledFor), label, webhookId, actorId, status, errorCode,
            UtcTime.toColumn(now));
    }

    public void finishDelivery(long id, String status, Long channelId, Long messageId, String errorCode, Instant now) {
        jdbc.update("""
            UPDATE guild_message_deliveries
            SET status=?,channel_id=?,discord_message_id=?,error_code=?,finished_at=?
            WHERE id=? AND status IN ('SENDING','UNCONFIRMED')
            """, status, channelId, messageId, errorCode, UtcTime.toColumn(now), id);
    }

    /** A process that stopped while sending leaves an unknown outcome: never replayed. */
    public int expireStaleDeliveries(Instant startedBefore, Instant now) {
        return jdbc.update("""
            UPDATE guild_message_deliveries SET status='UNCONFIRMED',error_code='discord_uncertain',finished_at=?
            WHERE status='SENDING' AND created_at<?
            """, UtcTime.toColumn(now), UtcTime.toColumn(startedBefore));
    }

    public List<DeliveryRow> deliveries(long guildId) {
        return jdbc.query("SELECT d.*," + personName("d.actor_user_id", "d.guild_id")
                + " AS actor_name FROM guild_message_deliveries d WHERE d.guild_id=? ORDER BY d.id DESC LIMIT 30",
            (row, index) -> new DeliveryRow(row.getLong("id"), row.getObject("schedule_id", Long.class),
                row.getString("label"), row.getString("channel_id"), row.getString("discord_message_id"),
                row.getString("status"), row.getString("error_code"), UtcTime.read(row, "created_at"),
                row.getString("actor_name")), guildId);
    }
}
