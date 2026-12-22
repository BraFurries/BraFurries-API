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
 * SQL for raffles. Whoever moves money or changes the status locks the raffle first
 * and balances after it, the same order Coddy uses for entries. Deadlines are compared
 * with the database clock, which is also the one that closes entries.
 */
@Repository
public class RaffleStore {
    static final int MAX_BALANCE = 2_000_000_000;
    private final JdbcTemplate jdbc;

    public RaffleStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record RaffleWrite(String title, String description, long channelId, String channelName, String prize,
                              int prizeCoins, Long prizeRoleId, String prizeRoleName, Integer prizeRoleSeconds,
                              int winnerCount, int entryPrice, Long requiredRoleId, String requiredRoleName,
                              Integer minLevel, Integer minMemberDays, Instant endsAt) {}
    public record RaffleRow(long id, long guildId, RaffleWrite data, String messageId, String status,
                            String announcement, String lastErrorCode, Integer createdBy, String createdByName,
                            int entryCount) {}
    public record Entry(int userId, long discordUserId, int paidAmount) {}
    public record WinnerRow(long id, long raffleId, int userId, long discordUserId, boolean replaced,
                            int coinsAwarded, Integer roleGrantId, String replaceReason, String name,
                            String username, String replacedByName) {}
    public record RoleGrant(int id, boolean extended) {}

    private static final String RAFFLES = "SELECT r.*,(SELECT COUNT(*) FROM guild_raffle_entries e WHERE e.raffle_id=r.id)"
        + " AS entry_count," + GuildMessageStore.personName("r.created_by_user_id", "r.guild_id")
        + " AS created_by_name FROM guild_raffles r ";

    private static RaffleRow raffle(ResultSet row, int index) throws SQLException {
        return new RaffleRow(row.getLong("id"), row.getLong("guild_id"), new RaffleWrite(
                row.getString("title"), row.getString("description"), row.getLong("channel_id"),
                row.getString("channel_name"), row.getString("prize"), row.getInt("prize_coins"),
                row.getObject("prize_role_id", Long.class), row.getString("prize_role_name"),
                row.getObject("prize_role_seconds", Integer.class), row.getInt("winner_count"), row.getInt("entry_price"),
                row.getObject("required_role_id", Long.class), row.getString("required_role_name"),
                row.getObject("min_level", Integer.class), row.getObject("min_member_days", Integer.class),
                UtcTime.read(row, "ends_at")),
            row.getString("message_id"), row.getString("status"), row.getString("announcement"),
            row.getString("last_error_code"), row.getObject("created_by_user_id", Integer.class),
            row.getString("created_by_name"), row.getInt("entry_count"));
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

    // Reads

    /** Everything still running, plus the most recent finished ones. */
    public List<RaffleRow> list(long guildId) {
        return jdbc.query(RAFFLES + """
            WHERE r.guild_id=?
            ORDER BY r.status IN ('PUBLISHING','OPEN') DESC,
                     CASE WHEN r.status IN ('PUBLISHING','OPEN') THEN r.ends_at END,r.id DESC
            LIMIT 50
            """, RaffleStore::raffle, guildId);
    }

    public Optional<RaffleRow> find(long guildId, long id) {
        return jdbc.query(RAFFLES + "WHERE r.guild_id=? AND r.id=?", RaffleStore::raffle, guildId, id)
            .stream().findFirst();
    }

    public int countRunning(long guildId) {
        return Objects.requireNonNull(jdbc.queryForObject(
            "SELECT COUNT(*) FROM guild_raffles WHERE guild_id=? AND status IN ('PUBLISHING','OPEN')",
            Integer.class, guildId));
    }

    public List<WinnerRow> winners(RaffleRow raffle) {
        return jdbc.query("SELECT w.*,(SELECT ud.username FROM user_discord ud WHERE ud.user_id=w.user_id LIMIT 1) AS username,"
                + GuildMessageStore.personName("w.user_id", "r.guild_id") + " AS name,"
                + GuildMessageStore.personName("w.replaced_by_user_id", "r.guild_id") + " AS replaced_by_name"
                + " FROM guild_raffle_winners w JOIN guild_raffles r ON r.id=w.raffle_id WHERE w.raffle_id=? ORDER BY w.id",
            (row, index) -> new WinnerRow(row.getLong("id"), row.getLong("raffle_id"), row.getInt("user_id"),
                row.getLong("discord_user_id"), "REPLACED".equals(row.getString("status")), row.getInt("coins_awarded"),
                row.getObject("role_grant_id", Integer.class), row.getString("replace_reason"), row.getString("name"),
                row.getString("username"), row.getString("replaced_by_name")), raffle.id());
    }

    public List<Entry> entries(long raffleId) {
        return jdbc.query("SELECT user_id,discord_user_id,paid_amount FROM guild_raffle_entries WHERE raffle_id=? ORDER BY user_id",
            RaffleStore::entry, raffleId);
    }

    /** Whoever entered and was never drawn, not even in a result that was replaced. */
    public List<Entry> candidates(long raffleId) {
        return jdbc.query("""
            SELECT e.user_id,e.discord_user_id,e.paid_amount FROM guild_raffle_entries e
            WHERE e.raffle_id=? AND NOT EXISTS (
                SELECT 1 FROM guild_raffle_winners w WHERE w.raffle_id=e.raffle_id AND w.user_id=e.user_id)
            """, RaffleStore::entry, raffleId);
    }

    private static Entry entry(ResultSet row, int index) throws SQLException {
        return new Entry(row.getInt("user_id"), row.getLong("discord_user_id"), row.getInt("paid_amount"));
    }

    /** Least recently touched first, so one that cannot be drawn never holds the others. */
    public List<RaffleRow> due(int limit) {
        return jdbc.query(RAFFLES + "WHERE r.status='OPEN' AND r.ends_at<=UTC_TIMESTAMP(6) ORDER BY r.updated_at,r.id LIMIT ?",
            RaffleStore::raffle, limit);
    }

    public List<RaffleRow> toAnnounce(int limit) {
        return jdbc.query(RAFFLES + "WHERE r.announcement='PENDING' ORDER BY r.updated_at,r.id LIMIT ?",
            RaffleStore::raffle, limit);
    }

    /** In a redraw, only whoever was drawn by it: replacing and drawing share one instant. */
    public List<Long> winnersToAnnounce(long raffleId) {
        return jdbc.queryForList("""
            SELECT w.discord_user_id FROM guild_raffle_winners w
            WHERE w.raffle_id=? AND w.status='ACTIVE' AND w.created_at>=COALESCE(
                (SELECT MAX(o.replaced_at) FROM guild_raffle_winners o WHERE o.raffle_id=w.raffle_id),w.created_at)
            ORDER BY w.id
            """, Long.class, raffleId);
    }

    // Raffle state

    public long create(long guildId, RaffleWrite data, int userId, Instant now) {
        return insert("""
            INSERT INTO guild_raffles
                (guild_id,channel_id,channel_name,title,description,prize,prize_coins,prize_role_id,prize_role_name,
                 prize_role_seconds,winner_count,entry_price,required_role_id,required_role_name,min_level,
                 min_member_days,ends_at,status,created_by_user_id,created_at,updated_at)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'PUBLISHING',?,?,?)
            """, guildId, data.channelId(), data.channelName(), data.title(), data.description(), data.prize(),
            data.prizeCoins(), data.prizeRoleId(), data.prizeRoleName(), data.prizeRoleSeconds(), data.winnerCount(),
            data.entryPrice(), data.requiredRoleId(), data.requiredRoleName(), data.minLevel(), data.minMemberDays(),
            UtcTime.toColumn(data.endsAt()), userId, UtcTime.toColumn(now), UtcTime.toColumn(now));
    }

    public boolean open(long id, long messageId, Instant now) {
        return jdbc.update("""
            UPDATE guild_raffles SET status='OPEN',message_id=?,updated_at=? WHERE id=? AND status='PUBLISHING'
            """, messageId, UtcTime.toColumn(now), id) == 1;
    }

    /** Coddy guaranteed that nothing was published, so nothing is left behind. */
    public void discardUnpublished(long id) {
        jdbc.update("DELETE FROM guild_raffles WHERE id=? AND status='PUBLISHING'", id);
    }

    public void abandonPublishing(long id, Instant now) {
        jdbc.update("""
            UPDATE guild_raffles SET status='CANCELLED',last_error_code='discord_uncertain',finished_at=?,updated_at=?
            WHERE id=? AND status='PUBLISHING'
            """, UtcTime.toColumn(now), UtcTime.toColumn(now), id);
    }

    /** A process that stopped midway leaves an unknown Discord outcome: never replayed. */
    public void expireStale(Duration age, Instant now) {
        Object before = UtcTime.toColumn(now.minus(age));
        jdbc.update("""
            UPDATE guild_raffles SET status='CANCELLED',last_error_code='discord_uncertain',finished_at=?,updated_at=?
            WHERE status='PUBLISHING' AND updated_at<?
            """, UtcTime.toColumn(now), UtcTime.toColumn(now), before);
        jdbc.update("""
            UPDATE guild_raffles SET announcement='UNCONFIRMED',last_error_code='discord_uncertain',updated_at=?
            WHERE announcement='SENDING' AND updated_at<?
            """, UtcTime.toColumn(now), before);
    }

    /** Must run in a transaction. */
    public boolean lock(long id, String status) {
        return !jdbc.queryForList("SELECT id FROM guild_raffles WHERE id=? AND status=? FOR UPDATE",
            Long.class, id, status).isEmpty();
    }

    /** Must run in a transaction. A result still being announced cannot be redrawn. */
    public boolean lockAnnounced(long id) {
        return !jdbc.queryForList("""
            SELECT id FROM guild_raffles
            WHERE id=? AND status='DRAWN' AND announcement NOT IN ('PENDING','SENDING') FOR UPDATE
            """, Long.class, id).isEmpty();
    }

    public boolean closeEntries(long guildId, long id, Instant now) {
        return jdbc.update("""
            UPDATE guild_raffles SET ends_at=LEAST(ends_at,UTC_TIMESTAMP(6)),updated_at=?
            WHERE guild_id=? AND id=? AND status='OPEN'
            """, UtcTime.toColumn(now), guildId, id) == 1;
    }

    public void drawn(long id, Instant now) {
        jdbc.update("""
            UPDATE guild_raffles SET status='DRAWN',announcement='PENDING',last_error_code=NULL,
                finished_at=COALESCE(finished_at,?),updated_at=? WHERE id=?
            """, UtcTime.toColumn(now), UtcTime.toColumn(now), id);
    }

    public void cancelled(long id, Instant now) {
        jdbc.update("""
            UPDATE guild_raffles SET status='CANCELLED',last_error_code=NULL,finished_at=?,updated_at=? WHERE id=?
            """, UtcTime.toColumn(now), UtcTime.toColumn(now), id);
    }

    public void reportProblem(long id, String code, Instant now) {
        jdbc.update("UPDATE guild_raffles SET last_error_code=?,updated_at=? WHERE id=?",
            code, UtcTime.toColumn(now), id);
    }

    public boolean claimAnnouncement(long id, Instant now) {
        return jdbc.update("""
            UPDATE guild_raffles SET announcement='SENDING',updated_at=? WHERE id=? AND announcement='PENDING'
            """, UtcTime.toColumn(now), id) == 1;
    }

    public void finishAnnouncement(long id, String from, String result, String code, Instant now) {
        jdbc.update("""
            UPDATE guild_raffles SET announcement=?,last_error_code=?,updated_at=? WHERE id=? AND announcement=?
            """, result, code, UtcTime.toColumn(now), id, from);
    }

    // Winners and prizes

    public void addWinner(long raffleId, Entry entry, int coins, RoleGrant grant, Instant now) {
        jdbc.update("""
            INSERT INTO guild_raffle_winners
                (raffle_id,user_id,discord_user_id,coins_awarded,role_grant_id,role_grant_extended,created_at)
            VALUES (?,?,?,?,?,?,?)
            """, raffleId, entry.userId(), entry.discordUserId(), coins, grant == null ? null : grant.id(),
            grant != null && grant.extended(), UtcTime.toColumn(now));
    }

    public boolean replaceWinner(long raffleId, long winnerId, int byUserId, String reason, Instant now) {
        return jdbc.update("""
            UPDATE guild_raffle_winners SET status='REPLACED',replaced_by_user_id=?,replace_reason=?,replaced_at=?
            WHERE raffle_id=? AND id=? AND status='ACTIVE'
            """, byUserId, reason, UtcTime.toColumn(now), raffleId, winnerId) == 1;
    }

    /**
     * Adds (or takes, when negative) up to the given coins, keeping the balance within its limits.
     * Must run in a transaction.
     *
     * @return how much really moved
     */
    public int moveCoins(long guildId, int userId, int amount) {
        if (amount == 0) return 0;
        jdbc.update("INSERT IGNORE INTO user_economy (server_guild_id,user_id,bank_balance) VALUES (?,?,0)", guildId, userId);
        int balance = Objects.requireNonNull(jdbc.queryForObject(
            "SELECT bank_balance FROM user_economy WHERE server_guild_id=? AND user_id=? FOR UPDATE",
            Integer.class, guildId, userId));
        int moved = amount > 0 ? Math.min(amount, Math.max(0, MAX_BALANCE - balance)) : -Math.min(-amount, Math.max(0, balance));
        jdbc.update("UPDATE user_economy SET bank_balance=? WHERE server_guild_id=? AND user_id=?",
            balance + moved, guildId, userId);
        return moved;
    }

    /**
     * Recorded as an ordinary manual grant, the same way Coddy delivers store roles: its reconciler
     * applies and removes the role, and people see it in the temporary roles panel.
     */
    public RoleGrant grantRole(RaffleRow raffle, Entry winner) {
        String reason = "Prêmio do sorteio: " + raffle.data().title();
        int author = raffle.createdBy() == null ? winner.userId() : raffle.createdBy();
        int seconds = raffle.data().prizeRoleSeconds();
        List<Integer> active = jdbc.queryForList("""
            SELECT id FROM user_temp_roles
            WHERE community_id=(SELECT community_id FROM community_discord WHERE guild_id=?)
              AND guild_id=? AND active_discord_user_id=? AND role_id=? FOR UPDATE
            """, Integer.class, raffle.guildId(), raffle.guildId(), winner.discordUserId(), raffle.data().prizeRoleId());
        if (!active.isEmpty()) {
            jdbc.update("""
                UPDATE user_temp_roles
                SET expiring_date=GREATEST(expiring_date,UTC_TIMESTAMP(6)) + INTERVAL ? SECOND,
                    updated_by_user_id=?,reason=?,sync_status='PENDING',version=version+1 WHERE id=?
                """, seconds, author, reason, active.getFirst());
            return new RoleGrant(active.getFirst(), true);
        }
        long id = insert("""
            INSERT INTO user_temp_roles
                (disc_community_id,disc_user_id,role_id,expiring_date,reason,community_id,guild_id,discord_user_id,
                 grant_source,request_id,status,sync_status,created_by_user_id,updated_by_user_id)
            SELECT cd.id,NULL,?,UTC_TIMESTAMP(6) + INTERVAL ? SECOND,?,cd.community_id,cd.guild_id,?,
                   'MANUAL',UUID(),'ACTIVE','PENDING',?,?
            FROM community_discord cd WHERE cd.guild_id=?
            """, raffle.data().prizeRoleId(), seconds, reason, winner.discordUserId(), author, author, raffle.guildId());
        return new RoleGrant((int) id, false);
    }

    /**
     * Takes back only the time this raffle gave. Time from the store or from the team, before or
     * after it, stays; with nothing left, the grant is already due and Coddy removes the role.
     */
    public void takeRoleBack(RaffleRow raffle, int grantId, int byUserId) {
        jdbc.update("""
            UPDATE user_temp_roles
            SET expiring_date=expiring_date - INTERVAL ? SECOND,updated_by_user_id=?,sync_status='PENDING',version=version+1
            WHERE id=? AND guild_id=? AND grant_source='MANUAL' AND status='ACTIVE'
            """, raffle.data().prizeRoleSeconds(), byUserId, grantId, raffle.guildId());
    }
}
