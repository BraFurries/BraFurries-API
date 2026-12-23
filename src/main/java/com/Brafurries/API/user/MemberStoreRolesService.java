package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.EconomyDtos.*;

import com.Brafurries.API.auth.common.AccountActor;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.repository.user.UserRepository;
import java.util.List;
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
        return new OwnedRolesResponse(jdbc.query(SELECT + " ORDER BY cd.name, item_name, eor.id", ROW, me.getId()));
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
