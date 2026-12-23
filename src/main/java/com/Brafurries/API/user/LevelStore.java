package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.LevelDtos.*;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

/** SQL for level roles and rewards. Coddy swaps the roles and delivers the prizes. */
@Repository
public class LevelStore {
    private final JdbcTemplate jdbc;

    public LevelStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record RewardWrite(String trigger, int level, int coins, Long roleId, String roleName, Integer roleSeconds,
                              Integer storeItemId, String itemName) {}

    /** Changes to one guild wait for each other, so two people saving never mix their lists. */
    public void lock(long guild) {
        jdbc.query("SELECT id FROM community_discord WHERE guild_id=? FOR UPDATE", row -> {}, guild);
    }

    public List<LevelRole> roles(long guild) {
        return jdbc.query("""
            SELECT min_level,role_id,role_name FROM guild_level_roles
            WHERE guild_id=? AND retired_at IS NULL ORDER BY min_level
            """, (row, index) -> new LevelRole(row.getInt("min_level"), row.getString("role_id"),
                row.getString("role_name")), guild);
    }

    public int countRetired(long guild) {
        return count("SELECT COUNT(*) FROM guild_level_roles WHERE guild_id=? AND retired_at IS NOT NULL", guild);
    }

    public boolean isLevelRole(long guild, long role) {
        return count("SELECT COUNT(*) FROM guild_level_roles WHERE guild_id=? AND role_id=?", guild, role) > 0;
    }

    public boolean isRewardRole(long guild, long role) {
        return count("SELECT COUNT(*) FROM guild_level_rewards WHERE guild_id=? AND role_id=? AND archived_at IS NULL",
            guild, role) > 0;
    }

    /** Everything is retired first: levels are free to be swapped, and what is not in the list stays retired. */
    public void replaceRoles(long guild, List<LevelRole> roles) {
        jdbc.update("UPDATE guild_level_roles SET retired_at=UTC_TIMESTAMP(6) WHERE guild_id=? AND retired_at IS NULL", guild);
        for (LevelRole role : roles) {
            jdbc.update("""
                INSERT INTO guild_level_roles (guild_id,role_id,role_name,min_level) VALUES (?,?,?,?)
                ON DUPLICATE KEY UPDATE role_name=VALUES(role_name),min_level=VALUES(min_level),retired_at=NULL
                """, guild, Long.valueOf(role.roleId()), role.roleName(), role.minLevel());
        }
    }

    private static final String REWARDS = "SELECT r.*,EXISTS(SELECT 1 FROM community_store s WHERE s.id=r.store_item_id"
        + " AND s.archived_at IS NULL) AS item_available,"
        + GuildMessageStore.personName("r.created_by_user_id", "r.guild_id")
        + " AS created_by_name FROM guild_level_rewards r WHERE r.guild_id=? AND r.archived_at IS NULL ";

    public List<LevelReward> rewards(long guild) {
        return query("ORDER BY r.trigger_type='EVERY',r.level_value,r.id", guild);
    }

    public Optional<LevelReward> reward(long guild, long id) {
        return query("AND r.id=?", guild, id).stream().findFirst();
    }

    private List<LevelReward> query(String suffix, Object... values) {
        return jdbc.query(REWARDS + suffix, (row, index) -> {
            Integer seconds = row.getObject("role_seconds", Integer.class);
            return new LevelReward(row.getLong("id"), row.getString("trigger_type"), row.getInt("level_value"),
                row.getInt("coins"), row.getString("role_name"), seconds == null ? null : seconds / 3600,
                row.getObject("store_item_id", Integer.class), row.getString("item_name"),
                row.getBoolean("item_available"), row.getString("created_by_name"));
        }, values);
    }

    public long createReward(long guild, RewardWrite reward, Integer author) {
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        Object[] values = {guild, reward.trigger(), reward.level(), reward.coins(), reward.roleId(), reward.roleName(),
            reward.roleSeconds(), reward.storeItemId(), reward.itemName(), author};
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO guild_level_rewards (guild_id,trigger_type,level_value,coins,role_id,role_name,role_seconds,
                    store_item_id,item_name,created_by_user_id) VALUES (?,?,?,?,?,?,?,?,?,?)
                """, Statement.RETURN_GENERATED_KEYS);
            for (int i = 0; i < values.length; i++) statement.setObject(i + 1, values[i]);
            return statement;
        }, keys);
        return Objects.requireNonNull(keys.getKey()).longValue();
    }

    public boolean archiveReward(long guild, long id) {
        return jdbc.update("""
            UPDATE guild_level_rewards SET archived_at=UTC_TIMESTAMP(6) WHERE guild_id=? AND id=? AND archived_at IS NULL
            """, guild, id) == 1;
    }

    /** Items Coddy can hand out: sold by the community itself, either plain or an equippable role of this guild. */
    public Optional<String> grantableItem(int community, long guild, int item) {
        return jdbc.query("""
            SELECT item_name FROM community_store
            WHERE id=? AND community_id=? AND archived_at IS NULL AND COALESCE(owner_user_id,0)=0
              AND ((service_type IS NULL AND is_service=b'0') OR (service_type='EQUIPPABLE_ROLE' AND service_guild_id=?))
            """, (row, index) -> row.getString("item_name").trim(), item, community, guild).stream().findFirst();
    }

    private int count(String sql, Object... values) {
        return Objects.requireNonNull(jdbc.queryForObject(sql, Integer.class, values));
    }
}
