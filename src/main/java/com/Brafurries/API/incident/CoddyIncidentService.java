package com.Brafurries.API.incident;

import static com.Brafurries.API.incident.CoddyIncidentDtos.*;

import com.Brafurries.API.auth.common.AccountActor;
import com.Brafurries.API.entity.community.CommunityAuditLog;
import com.Brafurries.API.entity.community.CommunityDiscord;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.Brafurries.API.repository.community.CommunityDiscordRepository;
import com.Brafurries.API.repository.community.CommunityRepository;
import com.Brafurries.API.repository.user.UserRepository;
import com.Brafurries.API.user.CommunityMemberIdentityResolver;
import com.Brafurries.API.user.GuildManagementAccessService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * Coddy command incidents (BraFurries-API#126 V2). Coddy writes one row per
 * failed invocation; this service lists them grouped by fingerprint, lets the
 * platform admin mark a group as fixed/ignored and request opt-in DMs to the
 * affected members (Coddy delivers them). Community staff get a read-only view
 * of their own guild. "Resolved" never implies "notified".
 */
@Service
public class CoddyIncidentService {

    static final int GROUP_LIMIT = 100;
    static final int INCIDENT_LIMIT = 200;
    private static final Pattern FINGERPRINT = Pattern.compile("^[0-9a-f]{40}$");

    /** Rows visible to the caller: everything (platform admin) or one Community guild. */
    record Scope(Integer communityId, Long guildId) {
        static final Scope GLOBAL = new Scope(null, null);

        String sql(String alias) {
            if (communityId == null) return "";
            return " AND " + alias + ".community_id = ? AND " + alias + ".guild_id = ?";
        }

        List<Object> args() {
            return communityId == null ? List.of() : List.of(communityId, guildId);
        }
    }

    private final JdbcTemplate jdbc;
    private final GuildManagementAccessService guildAccess;
    private final CommunityDiscordRepository discordLinks;
    private final CommunityRepository communities;
    private final CommunityAuditLogRepository auditLogs;
    private final UserRepository users;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactions;

    public CoddyIncidentService(
        JdbcTemplate jdbc,
        GuildManagementAccessService guildAccess,
        CommunityDiscordRepository discordLinks,
        CommunityRepository communities,
        CommunityAuditLogRepository auditLogs,
        UserRepository users,
        ObjectMapper objectMapper,
        PlatformTransactionManager transactionManager
    ) {
        this.jdbc = jdbc;
        this.guildAccess = guildAccess;
        this.discordLinks = discordLinks;
        this.communities = communities;
        this.auditLogs = auditLogs;
        this.users = users;
        this.objectMapper = objectMapper;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    // ----------------------------------------------------------- platform admin

    public IncidentGroupsResponse adminGroups(String status, Integer communityId) {
        return new IncidentGroupsResponse(groups(Scope.GLOBAL, status, null, communityId));
    }

    public IncidentGroupDetail adminGroup(String fingerprint) {
        return detail(Scope.GLOBAL, fingerprint);
    }

    public ActionResult setStatus(Authentication auth, String fingerprint, StatusRequest request) {
        requireFingerprint(fingerprint);
        String note = request.note() == null || request.note().isBlank() ? null : request.note().trim();
        if (note != null && note.length() > 500) {
            throw invalid("A observação deve ter no máximo 500 caracteres");
        }
        User actor = actor(auth);
        return transactions.execute(tx -> {
            boolean reopening = request.status() == IncidentStatus.OPEN;
            String from = reopening ? "status <> 'OPEN'" : "status = 'OPEN'";
            List<Map<String, Object>> affected = jdbc.queryForList(
                "SELECT community_id, COUNT(*) AS total, MAX(command_name) AS command_name"
                    + " FROM coddy_command_incidents WHERE error_fingerprint = ? AND " + from
                    + " GROUP BY community_id", fingerprint);
            int changed = reopening
                ? jdbc.update("""
                    UPDATE coddy_command_incidents
                    SET status = 'OPEN', resolved_at = NULL, resolved_by_user_id = NULL, resolution_note = NULL,
                        version = version + 1
                    WHERE error_fingerprint = ? AND status <> 'OPEN'
                    """, fingerprint)
                : jdbc.update("""
                    UPDATE coddy_command_incidents
                    SET status = ?, resolved_at = UTC_TIMESTAMP(6), resolved_by_user_id = ?, resolution_note = ?,
                        version = version + 1
                    WHERE error_fingerprint = ? AND status = 'OPEN'
                    """, request.status().name(), actor.getId(), note, fingerprint);
            for (Map<String, Object> row : affected) {
                Map<String, Object> metadata = new LinkedHashMap<>();
                metadata.put("status", request.status().name());
                metadata.put("incidents", ((Number) row.get("total")).intValue());
                metadata.put("commandName", row.get("command_name"));
                if (note != null) metadata.put("note", note);
                audit(row.get("community_id"), actor, "COMMAND_INCIDENTS_STATUS_CHANGED", fingerprint, metadata);
            }
            return new ActionResult(changed, 0);
        });
    }

    /** Opt-in DMs about a fixed group; only resolved incidents never notified before. */
    public ActionResult requestNotification(Authentication auth, String fingerprint, NotifyRequest request) {
        requireFingerprint(fingerprint);
        String message = request.message() == null ? "" : request.message().trim();
        if (message.length() < 10 || message.length() > 1000) {
            throw invalid("A mensagem deve ter de 10 a 1.000 caracteres");
        }
        User actor = actor(auth);
        return transactions.execute(tx -> {
            String notifiable = """
                FROM coddy_command_incidents
                WHERE error_fingerprint = ? AND status = 'RESOLVED' AND notification_status = 'NOT_REQUESTED'
                  AND discord_user_id IS NOT NULL
                """;
            List<Map<String, Object>> affected = jdbc.queryForList(
                "SELECT community_id, COUNT(*) AS total, COUNT(DISTINCT discord_user_id) AS members,"
                    + " MAX(command_name) AS command_name " + notifiable + " GROUP BY community_id",
                fingerprint);
            if (affected.isEmpty()) {
                throw invalid("Não há incidentes corrigidos com membros a avisar neste grupo");
            }
            Long members = jdbc.queryForObject("SELECT COUNT(DISTINCT discord_user_id) " + notifiable,
                Long.class, fingerprint);
            int changed = jdbc.update("""
                UPDATE coddy_command_incidents
                SET notification_status = 'PENDING', notification_requested_at = UTC_TIMESTAMP(6),
                    notification_requested_by_user_id = ?, notification_message = ?, notification_error = NULL,
                    version = version + 1
                """ + notifiable.replaceFirst("FROM coddy_command_incidents", ""),
                actor.getId(), message, fingerprint);
            for (Map<String, Object> row : affected) {
                Map<String, Object> metadata = new LinkedHashMap<>();
                metadata.put("incidents", ((Number) row.get("total")).intValue());
                metadata.put("members", ((Number) row.get("members")).intValue());
                metadata.put("commandName", row.get("command_name"));
                audit(row.get("community_id"), actor, "COMMAND_INCIDENT_NOTIFICATION_REQUESTED", fingerprint, metadata);
            }
            return new ActionResult(changed, members == null ? 0 : members.intValue());
        });
    }

    // ---------------------------------------------------- Community (read-only)

    public IncidentGroupsResponse guildGroups(Authentication auth, String guildId, String status) {
        Scope scope = guildScope(auth, guildId);
        return new IncidentGroupsResponse(groups(scope, status, null, null));
    }

    public IncidentGroupDetail guildGroup(Authentication auth, String guildId, String fingerprint) {
        return detail(guildScope(auth, guildId), fingerprint);
    }

    private Scope guildScope(Authentication auth, String guildId) {
        guildAccess.authorize(auth, guildId);
        long guild;
        try {
            guild = Long.parseLong(guildId);
        } catch (NumberFormatException exception) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Servidor não encontrado");
        }
        CommunityDiscord link = discordLinks.findByGuildId(guild)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Servidor não vinculado a uma Community"));
        return new Scope(link.getCommunity().getId(), guild);
    }

    // ------------------------------------------------------------------ queries

    List<IncidentGroup> groups(Scope scope, String status, String onlyFingerprint, Integer adminCommunity) {
        String filter = switch (status == null ? "OPEN" : status.toUpperCase()) {
            case "OPEN" -> "open_count > 0";
            case "RESOLVED" -> "open_count = 0 AND resolved_count > 0";
            case "IGNORED" -> "open_count = 0 AND resolved_count = 0";
            case "ALL" -> "1 = 1";
            default -> throw invalid("Situação inválida");
        };
        String where = adminCommunity != null ? " AND i.community_id = ?" : scope.sql("i");
        List<Object> args = new ArrayList<>(adminCommunity != null ? List.of(adminCommunity) : scope.args());
        if (onlyFingerprint != null) {
            where += " AND i.error_fingerprint = ?";
            args.add(onlyFingerprint);
        }
        String sql = """
            WITH scoped AS (
              SELECT * FROM coddy_command_incidents i WHERE 1 = 1 %s
            ), latest AS (
              SELECT error_fingerprint, command_name, error_type, error_summary,
                     ROW_NUMBER() OVER (PARTITION BY error_fingerprint ORDER BY occurred_at DESC, id DESC) AS rn
              FROM scoped
            )
            SELECT s.error_fingerprint, l.command_name, l.error_type, l.error_summary,
                   COUNT(*) AS occurrences, COUNT(DISTINCT s.discord_user_id) AS members,
                   COUNT(DISTINCT s.community_id) AS communities,
                   MIN(s.occurred_at) AS first_at, MAX(s.occurred_at) AS last_at,
                   SUM(s.status = 'OPEN') AS open_count, SUM(s.status = 'RESOLVED') AS resolved_count,
                   SUM(s.notification_status IN ('PENDING', 'SENDING')) AS pending,
                   SUM(s.notification_status = 'SENT') AS sent,
                   SUM(s.notification_status = 'FAILED') AS failed,
                   COUNT(DISTINCT CASE WHEN s.status = 'RESOLVED' AND s.notification_status = 'NOT_REQUESTED'
                                       THEN s.discord_user_id END) AS notifiable
            FROM scoped s
            JOIN latest l ON l.error_fingerprint = s.error_fingerprint AND l.rn = 1
            GROUP BY s.error_fingerprint, l.command_name, l.error_type, l.error_summary
            HAVING %s
            ORDER BY last_at DESC
            LIMIT %d
            """.formatted(where, filter, GROUP_LIMIT);
        return jdbc.query(sql, (rs, i) -> {
            long open = rs.getLong("open_count");
            long resolved = rs.getLong("resolved_count");
            return new IncidentGroup(
                rs.getString("error_fingerprint"),
                rs.getString("command_name"),
                rs.getString("error_type"),
                rs.getString("error_summary"),
                open > 0 ? IncidentStatus.OPEN : resolved > 0 ? IncidentStatus.RESOLVED : IncidentStatus.IGNORED,
                rs.getLong("occurrences"),
                rs.getLong("members"),
                rs.getLong("communities"),
                utc(rs, "first_at"),
                utc(rs, "last_at"),
                open,
                rs.getLong("pending"),
                rs.getLong("sent"),
                rs.getLong("failed"),
                rs.getLong("notifiable"));
        }, args.toArray());
    }

    IncidentGroupDetail detail(Scope scope, String fingerprint) {
        requireFingerprint(fingerprint);
        List<IncidentGroup> group = groups(scope, "ALL", fingerprint, null);
        if (group.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Incidente não encontrado");
        }
        List<Object> args = new ArrayList<>(List.of(fingerprint));
        args.addAll(scope.args());
        String sql = """
            SELECT i.*, c.name AS community_name,
                   %s AS member_name, ud.username AS member_username
            FROM coddy_command_incidents i
            LEFT JOIN communities c ON c.id = i.community_id
            LEFT JOIN user_discord ud ON ud.discord_user_id = i.discord_user_id
            WHERE i.error_fingerprint = ? %s
            ORDER BY i.occurred_at DESC, i.id DESC
            LIMIT %d
            """.formatted(
                CommunityMemberIdentityResolver.displayNameSql("ud.user_id", "i.community_id"),
                scope.sql("i"), INCIDENT_LIMIT);
        List<Incident> incidents = jdbc.query(sql, (rs, i) -> incident(rs), args.toArray());
        return new IncidentGroupDetail(group.get(0), incidents);
    }

    private static Incident incident(ResultSet rs) throws SQLException {
        long invocation = rs.getLong("invocation_id");
        String digits = String.valueOf(invocation);
        return new Incident(
            rs.getLong("id"),
            "C-" + digits.substring(Math.max(0, digits.length() - 6)),
            rs.getObject("community_id", Integer.class),
            rs.getString("community_name"),
            snowflake(rs, "guild_id"),
            snowflake(rs, "channel_id"),
            snowflake(rs, "discord_user_id"),
            rs.getString("member_name"),
            rs.getString("member_username"),
            rs.getString("command_name"),
            rs.getString("error_type"),
            rs.getString("error_summary"),
            utc(rs, "occurred_at"),
            IncidentStatus.valueOf(rs.getString("status")),
            utc(rs, "resolved_at"),
            rs.getString("resolution_note"),
            rs.getString("notification_status"),
            utc(rs, "notified_at"),
            rs.getString("notification_error"));
    }

    // ------------------------------------------------------------------ helpers

    private void audit(Object communityId, User actor, String action, String fingerprint, Map<String, Object> metadata) {
        if (communityId == null) {
            return; // DMs or guilds without a Community: nothing tenant-scoped to record
        }
        CommunityAuditLog audit = new CommunityAuditLog();
        audit.setCommunity(communities.getReferenceById(((Number) communityId).intValue()));
        audit.setActorUser(actor);
        audit.setAction(action);
        audit.setTargetType("COMMAND_INCIDENT_GROUP");
        audit.setTargetId(fingerprint);
        try {
            audit.setMetadata(objectMapper.writeValueAsString(metadata));
        } catch (JsonProcessingException exception) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Não foi possível registrar a auditoria");
        }
        auditLogs.save(audit);
    }

    // Overridable in tests.
    User actor(Authentication auth) {
        return AccountActor.find(users, auth)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Usuário não autenticado"));
    }

    private static void requireFingerprint(String fingerprint) {
        if (fingerprint == null || !FINGERPRINT.matcher(fingerprint).matches()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Incidente não encontrado");
        }
    }

    private static String snowflake(ResultSet rs, String column) throws SQLException {
        Long value = rs.getObject(column, Long.class);
        return value == null ? null : String.valueOf(value);
    }

    private static OffsetDateTime utc(ResultSet rs, String column) throws SQLException {
        LocalDateTime value = rs.getObject(column, LocalDateTime.class);
        return value == null ? null : value.atOffset(ZoneOffset.UTC);
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, message);
    }
}
