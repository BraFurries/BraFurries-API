package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.EconomyDtos.*;

import com.Brafurries.API.auth.common.AccountActor;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.repository.user.UserRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Equippable store roles seen from the member who owns them (site side).
 *
 * The API only records the desired state and marks it PENDING; Coddy is the only
 * one that touches Discord and reports APPLIED or FAILED.
 */
@Service
public class MemberStoreRolesService {
    private static final String STORE_PREFIX = "Compra na loja do Coddy:";
    private static final String RAFFLE_PREFIX = "Prêmio do sorteio:";
    private static final String SELECT = """
        SELECT eor.id, eor.guild_id, cd.name AS guild_name, eor.role_id, eor.equipped, eor.sync_status,
               COALESCE(NULLIF(TRIM(cs.item_name), ''), 'Cargo da loja') AS item_name
        FROM economy_owned_roles eor
        JOIN community_discord cd ON cd.community_id = eor.community_id AND cd.guild_id = eor.guild_id
        LEFT JOIN community_store cs ON cs.id = eor.store_item_id
        WHERE eor.owner_user_id = ?
        """;
    private static final RowMapper<OwnedRole> ROW = (rs, i) -> new OwnedRole(
        rs.getLong("id"),
        String.valueOf(rs.getLong("guild_id")),
        rs.getString("guild_name"),
        String.valueOf(rs.getLong("role_id")),
        rs.getString("item_name"),
        rs.getInt("equipped") == 1,
        rs.getString("sync_status"));

    private final UserRepository users;
    private final JdbcTemplate jdbc;

    public MemberStoreRolesService(UserRepository users, JdbcTemplate jdbc) {
        this.users = users;
        this.jdbc = jdbc;
    }

    public OwnedRolesResponse list(Authentication auth) {
        User me = actor(auth);
        return new OwnedRolesResponse(
            jdbc.query(SELECT + " ORDER BY cd.name, item_name, eor.id", ROW, me.getId()),
            activeTemporaryRoles(me.getId(), Instant.now()));
    }

    /**
     * Read only, from user_temp_roles: one entry per server and role (longest grant wins).
     * Remaining time uses the clock each source expires with (legacy: NOW(); API/store:
     * UTC_TIMESTAMP()). Portaria access roles are access control and are left out.
     */
    List<ActiveTemporaryRole> activeTemporaryRoles(int userId, Instant now) {
        List<ActiveTemporaryRole> rows = jdbc.query("""
            SELECT guild_id, guild_name, role_id, reason, remaining_seconds FROM (
              SELECT cd.guild_id, cd.name AS guild_name, t.role_id, t.reason,
                     CASE WHEN t.grant_source = 'LEGACY'
                          THEN TIMESTAMPDIFF(SECOND, NOW(), t.expiring_date)
                          ELSE TIMESTAMPDIFF(SECOND, UTC_TIMESTAMP(6), t.expiring_date) END AS remaining_seconds
              FROM user_temp_roles t
              JOIN community_discord cd ON cd.id = t.disc_community_id
              LEFT JOIN user_discord ud ON ud.id = t.disc_user_id
              LEFT JOIN portaria_base_config p ON p.server_guild_id = cd.guild_id
              WHERE t.status = 'ACTIVE'
                AND COALESCE(t.discord_user_id, ud.discord_user_id) IN
                    (SELECT mine.discord_user_id FROM user_discord mine WHERE mine.user_id = ?)
                AND t.role_id NOT IN (IFNULL(p.visitante_role_id, 0), IFNULL(p.acesso_provisorio_role_id, 0))
            ) active
            WHERE remaining_seconds > 0
            ORDER BY remaining_seconds DESC
            """, (rs, i) -> new ActiveTemporaryRole(
                String.valueOf(rs.getLong("guild_id")),
                rs.getString("guild_name"),
                String.valueOf(rs.getLong("role_id")),
                originLabel(rs.getString("reason")),
                now.plusSeconds(rs.getLong("remaining_seconds"))),
            userId);
        Set<String> seen = new HashSet<>();
        List<ActiveTemporaryRole> unique = new ArrayList<>();
        for (ActiveTemporaryRole role : rows) {
            if (seen.add(role.guildId() + ":" + role.roleId())) {
                unique.add(role);
            }
        }
        return unique;
    }

    /** Same labels as Coddy's /eco inventario; free-text staff reasons are never shown. */
    static String originLabel(String reason) {
        String text = reason == null ? "" : reason.trim();
        if (text.startsWith(STORE_PREFIX)) {
            return "Loja: " + text.substring(STORE_PREFIX.length()).trim();
        }
        if (text.startsWith(RAFFLE_PREFIX)) {
            return "Sorteio: " + text.substring(RAFFLE_PREFIX.length()).trim();
        }
        return switch (text) {
            case "Aniversário" -> "Aniversário";
            case "Bump Individual Reward" -> "Recompensa de bump";
            case "Bump Monthly Top 3 Reward" -> "Top 3 do bump no mês";
            default -> "Dado pela equipe";
        };
    }

    /** Idempotent: repeating the same state is a no-op unless the last attempt failed. */
    public OwnedRole setEquipped(Authentication auth, long ownedRoleId, boolean equipped) {
        User me = actor(auth);
        jdbc.update("""
            UPDATE economy_owned_roles
            SET equipped = ?, sync_status = 'PENDING', last_error_code = NULL, version = version + 1
            WHERE id = ? AND owner_user_id = ? AND (equipped <> ? OR sync_status = 'FAILED')
            """, equipped ? 1 : 0, ownedRoleId, me.getId(), equipped ? 1 : 0);
        List<OwnedRole> rows = jdbc.query(SELECT + " AND eor.id = ?", ROW, me.getId(), ownedRoleId);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Cargo não encontrado");
        }
        return rows.get(0);
    }

    User actor(Authentication auth) {
        return AccountActor.find(users, auth)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Usuário não autenticado"));
    }
}
