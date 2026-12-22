package com.Brafurries.API.platform.invite;

import com.Brafurries.API.creatorstudio.CreatorStudioAccessService;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.platform.PlatformAuthorizationService;
import com.Brafurries.API.platform.PlatformPermission;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import com.Brafurries.API.user.TeamRoleDiscordSyncService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Owner-issued, single-use links that carry preset access: platform approval,
 * personal platform permissions, official Community Team roles and Creator
 * Studio. Only a SHA-256 digest of the token is stored. Grants are applied at
 * redemption, in one transaction, after re-validating issuer, expiry, catalog
 * and roles. Platform permissions keep the existing personal + Team-role
 * intersection; this service only supplies the pieces.
 */
@Service
public class PlatformAccessInviteService {
    static final int DEFAULT_EXPIRY_DAYS = 7;
    static final int MAX_EXPIRY_DAYS = 90;
    private static final int MAX_LABEL = 120;
    private static final int MAX_ITEMS = 30;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final HexFormat HEX = HexFormat.of();
    private static final Pattern TOKEN = Pattern.compile("^[0-9a-f]{64}$");

    private final PlatformAuthorizationService authorization;
    private final CreatorStudioAccessService creatorStudio;
    private final JdbcTemplate jdbc;
    private final TeamRoleDiscordSyncService discordSync;

    public PlatformAccessInviteService(PlatformAuthorizationService authorization,
                                       CreatorStudioAccessService creatorStudio,
                                       JdbcTemplate jdbc) {
        this(authorization, creatorStudio, jdbc, null);
    }

    @Autowired
    public PlatformAccessInviteService(PlatformAuthorizationService authorization,
                                       CreatorStudioAccessService creatorStudio,
                                       JdbcTemplate jdbc,
                                       TeamRoleDiscordSyncService discordSync) {
        this.authorization = authorization;
        this.creatorStudio = creatorStudio;
        this.jdbc = jdbc;
        this.discordSync = discordSync;
    }

    public enum CreatorStudioGrant { FREE, PILOT_PRO }

    public record CreateInvite(String label, Integer expiresInDays, Boolean platformApproval,
                               List<String> permissions, List<Integer> roleIds,
                               CreatorStudioGrant creatorStudio) {}

    public record RoleRef(int id, String name) {}

    public record PermissionRef(String code, String label) {}

    public record PersonRef(int userId, String name) {}

    public record InviteView(long id, String label, String status, boolean platformApproval,
                             List<PermissionRef> permissions, List<RoleRef> roles,
                             CreatorStudioGrant creatorStudio, LocalDateTime createdAtUtc,
                             LocalDateTime expiresAtUtc, PersonRef issuedBy, PersonRef redeemedBy,
                             LocalDateTime redeemedAtUtc, LocalDateTime revokedAtUtc,
                             boolean membershipCreated) {}

    /** The raw token is returned once and never persisted or logged. */
    public record IssuedInvite(InviteView invite, String token) {}

    public record InvitePage(List<InviteView> items, int page, int pageSize, long total) {}

    /** What the link holder sees before signing in; no issuer or label. */
    public record Preview(String status, boolean platformApproval, List<PermissionRef> permissions,
                          List<RoleRef> roles, CreatorStudioGrant creatorStudio,
                          LocalDateTime expiresAtUtc) {}

    public record Redemption(boolean platformApproved, List<PermissionRef> permissions,
                             List<RoleRef> roles, String creatorStudio,
                             boolean membershipCreated, boolean membershipActive) {}

    // ---------------------------------------------------------------- owner

    @Transactional
    public IssuedInvite create(Authentication auth, CreateInvite input) {
        User owner = requireActiveOwner(auth);
        if (input == null) throw invalid("Dados do convite ausentes");
        String label = input.label() == null ? "" : input.label().trim();
        if (label.isEmpty() || label.length() > MAX_LABEL) {
            throw invalid("Informe para quem é o convite (até " + MAX_LABEL + " caracteres)");
        }
        int days = input.expiresInDays() == null ? DEFAULT_EXPIRY_DAYS : input.expiresInDays();
        if (days < 1 || days > MAX_EXPIRY_DAYS) {
            throw invalid("A validade deve ficar entre 1 e " + MAX_EXPIRY_DAYS + " dias");
        }
        Set<String> permissions = validPermissions(input.permissions());
        Set<Integer> roles = validRoles(input.roleIds());
        // Personal permissions only exist for approved people.
        boolean approval = Boolean.TRUE.equals(input.platformApproval()) || !permissions.isEmpty();
        if (!approval && roles.isEmpty() && input.creatorStudio() == null) {
            throw invalid("Escolha pelo menos um acesso para o convite");
        }

        String token = randomToken();
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                INSERT INTO platform_access_invites
                    (token_hash,label,platform_approval,creator_studio_grant,
                     issued_by_user_id,created_at,expires_at)
                VALUES (?,?,?,?,?,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6) + INTERVAL ? DAY)
                """, new String[] {"id"});
            statement.setString(1, hash(token));
            statement.setString(2, label);
            statement.setBoolean(3, approval);
            statement.setString(4, input.creatorStudio() == null ? null : input.creatorStudio().name());
            statement.setInt(5, owner.getId());
            statement.setInt(6, days);
            return statement;
        }, keys);
        long id = keys.getKey().longValue();
        for (String code : permissions) {
            jdbc.update("INSERT INTO platform_access_invite_permissions (invite_id,permission_code) VALUES (?,?)",
                id, code);
        }
        int community = authorization.officialCommunityId();
        for (Integer roleId : roles) {
            jdbc.update("INSERT INTO platform_access_invite_roles (invite_id,community_id,role_id) VALUES (?,?,?)",
                id, community, roleId);
        }
        return new IssuedInvite(view(id), token);
    }

    @Transactional(readOnly = true)
    public InvitePage list(Authentication auth, String status, int page, int pageSize) {
        requireActiveOwner(auth);
        String filter = status == null || status.isBlank() ? "ALL" : status.trim().toUpperCase(Locale.ROOT);
        if (!List.of("ALL", "ACTIVE", "EXPIRED", "REDEEMED", "REVOKED").contains(filter)
            || page < 1 || page > 100_000 || pageSize < 1 || pageSize > 50) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Filtro ou paginação inválida");
        }
        // Fixed fragments only; EXPIRED is an ACTIVE row past its deadline.
        String where = switch (filter) {
            case "ACTIVE" -> " WHERE i.status='ACTIVE' AND i.expires_at>UTC_TIMESTAMP(6)";
            case "EXPIRED" -> " WHERE i.status='ACTIVE' AND i.expires_at<=UTC_TIMESTAMP(6)";
            case "REDEEMED" -> " WHERE i.status='REDEEMED'";
            case "REVOKED" -> " WHERE i.status='REVOKED'";
            default -> "";
        };
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM platform_access_invites i" + where, Long.class);
        List<Long> ids = jdbc.queryForList("SELECT i.id FROM platform_access_invites i" + where
            + " ORDER BY i.created_at DESC, i.id DESC LIMIT ? OFFSET ?", Long.class,
            pageSize, (long) (page - 1) * pageSize);
        List<InviteView> items = new ArrayList<>(ids.size());
        for (Long id : ids) items.add(view(id));
        return new InvitePage(items, page, pageSize, total == null ? 0 : total);
    }

    @Transactional
    public void revoke(Authentication auth, long id) {
        User owner = requireActiveOwner(auth);
        int changed = jdbc.update("""
            UPDATE platform_access_invites
               SET status='REVOKED',revoked_by_user_id=?,revoked_at=UTC_TIMESTAMP(6)
             WHERE id=? AND status='ACTIVE'
            """, owner.getId(), id);
        if (changed != 1) throw conflict("Convite já utilizado, revogado ou inexistente");
    }

    /** Replaces a lost link. The old link stops working immediately; expiry is kept. */
    @Transactional
    public IssuedInvite renewLink(Authentication auth, long id) {
        requireActiveOwner(auth);
        String token = randomToken();
        int changed = jdbc.update("""
            UPDATE platform_access_invites SET token_hash=?
             WHERE id=? AND status='ACTIVE' AND expires_at>UTC_TIMESTAMP(6)
            """, hash(token), id);
        if (changed != 1) throw conflict("Só é possível gerar um novo link para convites ativos");
        return new IssuedInvite(view(id), token);
    }

    // ------------------------------------------------------- link holder

    @Transactional(readOnly = true)
    public Preview preview(String token) {
        Map<String, Object> row = findByToken(token, false);
        long id = ((Number) row.get("id")).longValue();
        return new Preview(effectiveStatus(row), bool(row.get("platform_approval")),
            permissionsOf(id), rolesOf(id), studio(row.get("creator_studio_grant")),
            time(row.get("expires_at")));
    }

    @Transactional
    public Redemption redeem(Authentication auth, String token) {
        User user = authorization.currentUser(auth);
        if (user.getId() == null || user.getMergedIntoUser() != null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Conta consolidada ou indisponível");
        }
        Map<String, Object> row = findByToken(token, true);
        switch (effectiveStatus(row)) {
            case "REDEEMED" -> throw new ResponseStatusException(HttpStatus.GONE, "Este convite já foi utilizado");
            case "REVOKED" -> throw new ResponseStatusException(HttpStatus.GONE, "Este convite foi cancelado");
            case "EXPIRED" -> throw new ResponseStatusException(HttpStatus.GONE, "Este convite expirou");
            default -> { }
        }
        long id = ((Number) row.get("id")).longValue();
        int issuer = ((Number) row.get("issued_by_user_id")).intValue();
        int userId = user.getId();
        if (issuer == userId) throw conflict("O próprio emissor não pode usar este convite");
        // The grant is only as good as its issuer: it must still be the owner.
        if (!authorization.resolveUserId(issuer).access().owner()) {
            throw new ResponseStatusException(HttpStatus.GONE, "Este convite não é mais válido");
        }

        List<PermissionRef> permissions = permissionsOf(id).stream()
            .filter(permission -> isKnownActivePermission(permission.code())).toList();
        List<RoleRef> roles = activeOfficialRoles(id);

        // Membership first: a banned account fails before anything is granted.
        boolean membershipCreated = false;
        boolean membershipActive = false;
        if (!roles.isEmpty()) {
            int community = authorization.officialCommunityId();
            List<Map<String, Object>> memberships = jdbc.queryForList("""
                SELECT banned,is_present,approval_required,approved
                  FROM user_community_status
                 WHERE community_id=? AND user_id=? FOR UPDATE
                """, community, userId);
            if (memberships.isEmpty()) {
                // Platform membership for people outside every network (e.g.
                // Telegram/meet-only staff). Invite columns stay NULL: the Discord
                // bot reads them as Discord invite codes.
                jdbc.update("""
                    INSERT INTO user_community_status
                        (user_id,community_id,member_since,last_join_date,is_present,
                         approved,banned,is_vip,is_partner,birthday_mentionable,approval_required)
                    VALUES (?,?,NOW(),NOW(),1,b'0',b'0',b'0',b'0',0,0)
                    """, userId, community);
                membershipCreated = true;
                membershipActive = true;
            } else {
                Map<String, Object> membership = memberships.get(0);
                if (bool(membership.get("banned"))) {
                    throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "Esta conta está banida da comunidade e não pode usar o convite");
                }
                membershipActive = bool(membership.get("is_present"))
                    && (Boolean.FALSE.equals(nullableBool(membership.get("approval_required")))
                        || bool(membership.get("approved")));
            }
        }

        boolean approved = false;
        if (bool(row.get("platform_approval")) || !permissions.isEmpty()) {
            Integer exists = jdbc.queryForObject(
                "SELECT COUNT(*) FROM platform_authorized_users WHERE user_id=?", Integer.class, userId);
            if (exists == null || exists == 0) {
                jdbc.update("INSERT INTO platform_authorized_users (user_id,approved_by_user_id) VALUES (?,?)",
                    userId, issuer);
                audit(issuer, "PERSON_APPROVED", userId, null);
            }
            approved = true;
        }
        for (PermissionRef permission : permissions) {
            Integer exists = jdbc.queryForObject("""
                SELECT COUNT(*) FROM platform_user_permissions WHERE user_id=? AND permission_code=?
                """, Integer.class, userId, permission.code());
            if (exists == null || exists == 0) {
                jdbc.update("""
                    INSERT INTO platform_user_permissions (user_id,permission_code,granted_by_user_id)
                    VALUES (?,?,?)
                    """, userId, permission.code(), issuer);
                audit(issuer, "PERSON_PERMISSION_GRANTED", userId, permission.code());
            }
        }
        int community = authorization.officialCommunityId();
        for (RoleRef role : roles) {
            Integer assigned = jdbc.queryForObject("""
                SELECT COUNT(*) FROM community_team_role_assignments
                 WHERE community_id=? AND role_id=? AND user_id=?
                """, Integer.class, community, role.id(), userId);
            if (assigned == null || assigned == 0) {
                jdbc.update("""
                    INSERT INTO community_team_role_assignments (community_id,role_id,user_id)
                    VALUES (?,?,?)
                    """, community, role.id(), userId);
                jdbc.update("""
                    INSERT INTO community_audit_log
                        (community_id,actor_user_id,actor_type,action,target_type,target_id,metadata,created_at)
                    VALUES (?,?,'HUMAN','TEAM_MEMBER_ASSIGNED','TEAM_ROLE_ASSIGNMENT',?,?,UTC_TIMESTAMP(6))
                    """, community, issuer, role.id() + ":" + userId,
                    "{\"roleId\":" + role.id() + ",\"userId\":" + userId + ",\"accessInviteId\":" + id + "}");
            }
        }
        if (discordSync != null && !roles.isEmpty()) {
            discordSync.recomputeUsers(community, List.of(userId));
        }
        String studio = "NONE";
        CreatorStudioGrant studioGrant = studio(row.get("creator_studio_grant"));
        if (studioGrant != null) {
            studio = creatorStudio.grantFromInvite(issuer, userId,
                studioGrant == CreatorStudioGrant.PILOT_PRO).name();
        }

        jdbc.update("""
            UPDATE platform_access_invites
               SET status='REDEEMED',redeemed_by_user_id=?,redeemed_at=UTC_TIMESTAMP(6),
                   membership_created=?
             WHERE id=? AND status='ACTIVE'
            """, userId, membershipCreated, id);
        return new Redemption(approved, permissions, roles, studio, membershipCreated, membershipActive);
    }

    // ------------------------------------------------------------ helpers

    private User requireActiveOwner(Authentication auth) {
        User owner = authorization.requireOwner(auth);
        if (owner.getId() == null || owner.getMergedIntoUser() != null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Conta proprietária consolidada ou indisponível");
        }
        if (authorization.officialCommunityId() <= 0) {
            throw conflict("Comunidade oficial não configurada");
        }
        return owner;
    }

    private Set<String> validPermissions(Collection<String> codes) {
        Set<String> result = new LinkedHashSet<>();
        if (codes == null) return result;
        if (codes.size() > MAX_ITEMS) throw invalid("Permissões demais em um único convite");
        for (String code : codes) {
            if (!isKnownActivePermission(code)) throw invalid("Permissão de plataforma inválida ou inativa");
            result.add(code);
        }
        return result;
    }

    private boolean isKnownActivePermission(String code) {
        if (code == null) return false;
        try {
            PlatformPermission.valueOf(code);
        } catch (IllegalArgumentException unknown) {
            return false;
        }
        Integer active = jdbc.queryForObject(
            "SELECT COUNT(*) FROM platform_permission_catalog WHERE code=? AND active=1", Integer.class, code);
        return active != null && active == 1;
    }

    private Set<Integer> validRoles(Collection<Integer> roleIds) {
        Set<Integer> result = new LinkedHashSet<>();
        if (roleIds == null) return result;
        if (roleIds.size() > MAX_ITEMS) throw invalid("Cargos demais em um único convite");
        for (Integer roleId : roleIds) {
            Integer valid = roleId == null ? null : jdbc.queryForObject("""
                SELECT COUNT(*) FROM community_team_roles WHERE id=? AND community_id=? AND active=1
                """, Integer.class, roleId, authorization.officialCommunityId());
            if (valid == null || valid != 1) throw invalid("Cargo do Time inválido ou inativo");
            result.add(roleId);
        }
        return result;
    }

    private Map<String, Object> findByToken(String token, boolean forUpdate) {
        if (token == null || !TOKEN.matcher(token).matches()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Convite não encontrado");
        }
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT id,status,platform_approval,creator_studio_grant,issued_by_user_id,expires_at,
                   expires_at<=UTC_TIMESTAMP(6) AS expired
              FROM platform_access_invites WHERE token_hash=?
            """ + (forUpdate ? " FOR UPDATE" : ""), hash(token));
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Convite não encontrado");
        return rows.get(0);
    }

    private static String effectiveStatus(Map<String, Object> row) {
        String status = String.valueOf(row.get("status"));
        return "ACTIVE".equals(status) && bool(row.get("expired")) ? "EXPIRED" : status;
    }

    private InviteView view(long id) {
        Map<String, Object> row = jdbc.queryForMap("""
            SELECT i.*, i.expires_at<=UTC_TIMESTAMP(6) AS expired,
                   issuer.display_name AS issuer_display, issuer.username AS issuer_username,
                   redeemer.display_name AS redeemer_display, redeemer.username AS redeemer_username
              FROM platform_access_invites i
              JOIN users issuer ON issuer.id=i.issued_by_user_id
              LEFT JOIN users redeemer ON redeemer.id=i.redeemed_by_user_id
             WHERE i.id=?
            """, id);
        Number redeemer = (Number) row.get("redeemed_by_user_id");
        int issuerId = ((Number) row.get("issued_by_user_id")).intValue();
        return new InviteView(id, String.valueOf(row.get("label")), effectiveStatus(row),
            bool(row.get("platform_approval")), permissionsOf(id), rolesOf(id),
            studio(row.get("creator_studio_grant")), time(row.get("created_at")),
            time(row.get("expires_at")),
            new PersonRef(issuerId, name(row.get("issuer_display"), row.get("issuer_username"), issuerId)),
            redeemer == null ? null : new PersonRef(redeemer.intValue(),
                name(row.get("redeemer_display"), row.get("redeemer_username"), redeemer.intValue())),
            time(row.get("redeemed_at")), time(row.get("revoked_at")),
            bool(row.get("membership_created")));
    }

    private List<PermissionRef> permissionsOf(long id) {
        return jdbc.query("""
            SELECT p.permission_code, c.label
              FROM platform_access_invite_permissions p
              JOIN platform_permission_catalog c ON c.code=p.permission_code
             WHERE p.invite_id=? ORDER BY c.area, c.code
            """, (rs, n) -> new PermissionRef(rs.getString(1), rs.getString(2)), id);
    }

    private List<RoleRef> rolesOf(long id) {
        return jdbc.query("""
            SELECT r.id, r.name FROM platform_access_invite_roles ir
              JOIN community_team_roles r ON r.community_id=ir.community_id AND r.id=ir.role_id
             WHERE ir.invite_id=? ORDER BY r.name, r.id
            """, (rs, n) -> new RoleRef(rs.getInt(1), rs.getString(2)), id);
    }

    /** Roles still active and still in the official Community at redemption time. */
    private List<RoleRef> activeOfficialRoles(long id) {
        return jdbc.query("""
            SELECT r.id, r.name FROM platform_access_invite_roles ir
              JOIN community_team_roles r ON r.community_id=ir.community_id AND r.id=ir.role_id
             WHERE ir.invite_id=? AND r.community_id=? AND r.active=1
             ORDER BY r.name, r.id
            """, (rs, n) -> new RoleRef(rs.getInt(1), rs.getString(2)), id, authorization.officialCommunityId());
    }

    private void audit(int actor, String action, int subject, String permission) {
        jdbc.update("""
            INSERT INTO platform_access_audit (actor_user_id,action,subject_user_id,role_id,permission_code)
            VALUES (?,?,?,NULL,?)
            """, actor, action, subject, permission);
    }

    private static LocalDateTime time(Object value) {
        if (value == null) return null;
        if (value instanceof LocalDateTime local) return local;
        if (value instanceof java.sql.Timestamp timestamp) return timestamp.toLocalDateTime();
        throw new IllegalStateException("Unexpected temporal type " + value.getClass());
    }

    private static CreatorStudioGrant studio(Object value) {
        return value == null ? null : CreatorStudioGrant.valueOf(String.valueOf(value));
    }

    private static boolean bool(Object value) {
        return Boolean.TRUE.equals(nullableBool(value));
    }

    private static Boolean nullableBool(Object value) {
        if (value == null) return null;
        if (value instanceof Boolean b) return b;
        if (value instanceof Number n) return n.intValue() != 0;
        if (value instanceof byte[] bytes) return bytes.length > 0 && bytes[0] != 0;
        return Boolean.parseBoolean(String.valueOf(value));
    }

    private static String name(Object display, Object username, int id) {
        if (display != null && !String.valueOf(display).isBlank()) return String.valueOf(display);
        if (username != null && !String.valueOf(username).isBlank()) return String.valueOf(username);
        return "Usuário " + id;
    }

    private static String randomToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return HEX.formatHex(bytes);
    }

    static String hash(String token) {
        try {
            return HEX.formatHex(MessageDigest.getInstance("SHA-256")
                .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, message);
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }
}
