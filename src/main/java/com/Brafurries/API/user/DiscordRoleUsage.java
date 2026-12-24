package com.Brafurries.API.user;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Where a Discord role is already managed by Coddy in a server.
 *
 * Features that add and remove a role on their own (equippable store roles,
 * level roles, role panels) need a role that nobody else manages, or one feature
 * would undo the other. Each caller says what to ignore: its own item, its own
 * level list or its own panel. Returns a short Portuguese description of the
 * first other use found, or null when the role is free.
 */
public final class DiscordRoleUsage {
    /** What the caller owns and must not count as a conflict. */
    public record Exclude(Integer storeItemId, boolean levelRoles, Long panelId) {
        public static Exclude storeItem(Integer itemId) {
            return new Exclude(itemId, false, null);
        }

        public static Exclude ownLevelRoles() {
            return new Exclude(null, true, null);
        }

        public static Exclude panel(Long panelId) {
            return new Exclude(null, false, panelId);
        }
    }

    private final JdbcTemplate jdbc;

    public DiscordRoleUsage(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public String usedBy(long guild, long roleId, Exclude exclude) {
        String listed = "(^|[^0-9])" + roleId + "([^0-9]|$)";
        if (count("""
            SELECT COUNT(*) FROM portaria_base_config WHERE server_guild_id = ?
              AND ? IN (IFNULL(visitante_role_id,0), IFNULL(acesso_provisorio_role_id,0),
                        IFNULL(maior_18_role_id,0), IFNULL(menor_18_role_id,0))
            """, guild, roleId)) {
            return "a Portaria";
        }
        List<String> settings = jdbc.query("""
            SELECT CASE
                     WHEN auto_join_role_ids REGEXP ? THEN 'os cargos automáticos'
                     WHEN staff_roles REGEXP ? THEN 'os cargos da staff'
                     WHEN vip_roles REGEXP ? THEN 'o VIP'
                     WHEN ? IN (IFNULL(bump_reward_temp_role_id,0), IFNULL(bump_monthly_reward_role_id,0)) THEN 'as recompensas do Bump'
                   END AS used_by
            FROM config_server_settings WHERE server_guild_id = ?
            """, (rs, i) -> rs.getString("used_by"), listed, listed, listed, roleId, guild);
        if (!settings.isEmpty() && settings.get(0) != null) {
            return settings.get(0);
        }
        if (count("SELECT COUNT(*) FROM community_team_role_discord_roles WHERE guild_id = ? AND discord_role_id = ?",
            guild, roleId)) {
            return "um cargo interno sincronizado com o Discord";
        }
        Integer item = exclude.storeItemId();
        if (count("""
            SELECT COUNT(*) FROM community_store
            WHERE service_guild_id = ? AND service_role_id = ? AND archived_at IS NULL AND (? IS NULL OR id <> ?)
            """, guild, roleId, item, item)) {
            return exclude.storeItemId() == null ? "um item da loja" : "outro item da loja";
        }
        if (!exclude.levelRoles() && count(
            "SELECT COUNT(*) FROM guild_level_roles WHERE guild_id = ? AND role_id = ? AND retired_at IS NULL",
            guild, roleId)) {
            return "os cargos por nível";
        }
        if (count("SELECT COUNT(*) FROM guild_level_rewards WHERE guild_id = ? AND role_id = ? AND archived_at IS NULL",
            guild, roleId)) {
            return "uma recompensa de nível";
        }
        Long panel = exclude.panelId();
        if (count("""
            SELECT COUNT(*) FROM discord_role_panel_options o
            JOIN discord_role_panels p ON p.id = o.panel_id
            WHERE p.guild_id = ? AND o.role_id = ? AND p.deleted_at IS NULL AND (? IS NULL OR p.id <> ?)
            """, guild, roleId, panel, panel)) {
            return exclude.panelId() == null ? "um painel de cargos" : "outro painel de cargos";
        }
        return null;
    }

    private boolean count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value != null && value > 0;
    }
}
