package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.CommunityActivityDtos.*;

import com.Brafurries.API.entity.community.Community;
import com.Brafurries.API.entity.community.CommunityAuditLog;
import com.Brafurries.API.entity.community.CommunityDiscord;
import com.Brafurries.API.entity.community.CommunityTeamDemand;
import com.Brafurries.API.entity.community.CommunityTeamRole;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.entity.user.UserCommunityStatus;
import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.Brafurries.API.repository.community.CommunityDiscordRepository;
import com.Brafurries.API.repository.community.CommunityTeamDemandRepository;
import com.Brafurries.API.repository.community.CommunityTeamRoleRepository;
import com.Brafurries.API.repository.user.UserCommunityStatusRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class CommunityActivityService {
    private static final Logger log = LoggerFactory.getLogger(CommunityActivityService.class);
    private static final int DEFAULT_LIMIT = 30;
    private static final int MAX_LIMIT = 100;
    private static final String EMPTY_ACTION_SENTINEL = "__NO_ACTIVITY_ACTION__";

    // Every action written to community_audit_log, with the category shown in Activity.
    private static final Map<String, ActionDefinition> ACTIONS = Map.ofEntries(
        action("TEAM_ROLE_CREATED", ActivityCategory.TEAM),
        action("TEAM_ROLE_UPDATED", ActivityCategory.TEAM),
        action("TEAM_ROLE_ACTIVE_CHANGED", ActivityCategory.TEAM),
        action("TEAM_ROLE_DELETED", ActivityCategory.TEAM),
        action("TEAM_DEMAND_CREATED", ActivityCategory.TEAM),
        action("TEAM_DEMAND_UPDATED", ActivityCategory.TEAM),
        action("TEAM_DEMAND_DELETED", ActivityCategory.TEAM),
        action("TEAM_MEMBER_ASSIGNED", ActivityCategory.TEAM),
        action("TEAM_MEMBER_REMOVED", ActivityCategory.TEAM),
        action("TEAM_ROLE_DISCORD_LINKED", ActivityCategory.TEAM),
        action("TEAM_ROLE_DISCORD_UNLINKED", ActivityCategory.TEAM),
        action("COMMUNITY_CAPABILITY_GRANTED", ActivityCategory.ACCESS),
        action("COMMUNITY_CAPABILITY_REVOKED", ActivityCategory.ACCESS),
        action("TEAM_ROLE_CAPABILITY_GRANTED", ActivityCategory.ACCESS),
        action("TEAM_ROLE_CAPABILITY_REVOKED", ActivityCategory.ACCESS),
        action("MEMBER_NOTE_CREATED", ActivityCategory.NOTES),
        action("MEMBER_NOTE_UPDATED", ActivityCategory.NOTES),
        action("MEMBER_NOTE_ARCHIVED", ActivityCategory.NOTES),
        action("RECRUITMENT_PROCESS_CREATED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_PROCESS_IMPORTED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_PROCESS_RENAMED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_PROCESS_PUBLISHED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_PROCESS_CANCELLED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_PROCESS_ARCHIVED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_PROCESS_PURGED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_DRAFT_UPDATED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_DRAFT_DELETED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_TERMS_UPDATED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_ELIGIBILITY_UPDATED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_ATTEMPT_POLICY_UPDATED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_GRADE_POLICY_UPDATED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_DECISION_POLICY_UPDATED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_ENROLLMENT_OPENED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_ENROLLMENT_CLOSED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_STAGE_ADDED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_STAGE_UPDATED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_STAGE_REMOVED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_STAGES_REORDERED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_DECIDER_ASSIGNED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_DECIDER_REVOKED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_REVIEWER_ASSIGNED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_REVIEWER_REVOKED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_APPLICATION_SUBMITTED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_APPLICATION_ARCHIVED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_CANDIDATE_ATTEMPT_STARTED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_CANDIDATE_ATTEMPT_SUBMITTED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_ASSESSMENT_SUBMITTED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_BALLOT_CAST", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_STAGE_DECIDED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_RESULT_PUBLISHED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_WAITLIST_PROMOTED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_WAITLIST_REORDERED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_REAPPLY_COOLDOWN_SET", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_REAPPLY_COOLDOWN_CLEARED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_EXAM_BLOCK_APPEAL_REQUESTED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_EXAM_BLOCK_APPEAL_DENIED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_EXAM_ATTEMPT_REINSTATED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_EXAM_FOCUS_WARNING_ACKNOWLEDGED", ActivityCategory.RECRUITMENT),
        action("RECRUITMENT_OBJECTIVE_ATTEMPT_GRADED", ActivityCategory.RECRUITMENT),
        action("MODERATION_STAFF_ROLES_UPDATED", ActivityCategory.MODERATION),
        action("COLLABORATIVE_MODERATION_UPDATED", ActivityCategory.MODERATION),
        action("PORTARIA_BYPASS_CREATED", ActivityCategory.MODERATION),
        action("PORTARIA_BYPASS_UPDATED", ActivityCategory.MODERATION),
        action("PORTARIA_BYPASS_REMOVED", ActivityCategory.MODERATION),
        action("PORTARIA_CLARIFICATION_CONFIG", ActivityCategory.MODERATION),
        action("BACKUP_SETTINGS_UPDATED", ActivityCategory.SERVER),
        action("BACKUP_CREATE_REQUESTED", ActivityCategory.SERVER),
        action("BACKUP_RESTORE_REQUESTED", ActivityCategory.SERVER),
        action("BACKUP_DELETED", ActivityCategory.SERVER),
        action("THEME_CREATED", ActivityCategory.SERVER),
        action("THEME_UPDATED", ActivityCategory.SERVER),
        action("THEME_DELETED", ActivityCategory.SERVER),
        action("THEME_APPLY_REQUESTED", ActivityCategory.SERVER),
        action("THEME_RESTORE_REQUESTED", ActivityCategory.SERVER),
        action("WEBHOOK_CREATED", ActivityCategory.SERVER),
        action("WEBHOOK_DELETED", ActivityCategory.SERVER),
        action("WEBHOOK_MESSAGE_SENT", ActivityCategory.SERVER),
        action("WEBHOOK_MESSAGE_EDITED", ActivityCategory.SERVER),
        action("MESSAGE_TEMPLATE_SAVED", ActivityCategory.SERVER),
        action("MESSAGE_TEMPLATE_DELETED", ActivityCategory.SERVER),
        action("MESSAGE_SCHEDULE_SAVED", ActivityCategory.SERVER),
        action("MESSAGE_SCHEDULE_PAUSED", ActivityCategory.SERVER),
        action("MESSAGE_SCHEDULE_RESUMED", ActivityCategory.SERVER),
        action("MESSAGE_SCHEDULE_DELETED", ActivityCategory.SERVER),
        action("THEME_SCHEDULED", ActivityCategory.SERVER),
        action("THEME_SCHEDULE_RESUMED", ActivityCategory.SERVER),
        action("THEME_SCHEDULE_CANCELLED", ActivityCategory.SERVER),
        action("FORM_SAVED", ActivityCategory.SERVER),
        action("FORM_PUBLISHED", ActivityCategory.SERVER),
        action("FORM_CLOSED", ActivityCategory.SERVER),
        action("FORM_DELETED", ActivityCategory.SERVER),
        action("FORM_RESPONSE_APPROVED", ActivityCategory.SERVER),
        action("FORM_RESPONSE_REJECTED", ActivityCategory.SERVER),
        action("RAFFLE_CREATED", ActivityCategory.SERVER),
        action("RAFFLE_ENDED_EARLY", ActivityCategory.SERVER),
        action("RAFFLE_CANCELLED", ActivityCategory.SERVER),
        action("RAFFLE_REDRAWN", ActivityCategory.SERVER),
        action("WEBHOOK_ACTION_REJECTED", ActivityCategory.SERVER),
        action("WEBHOOK_ACTION_UNCONFIRMED", ActivityCategory.SERVER),
        action("TEMPORARY_ROLE_GRANTED", ActivityCategory.SERVER),
        action("TEMPORARY_ROLE_RENEWED", ActivityCategory.SERVER),
        action("TEMPORARY_ROLE_CANCELLED", ActivityCategory.SERVER),
        action("XP_CONFIG_UPDATED", ActivityCategory.COMMUNITY),
        action("LEVEL_ROLES_UPDATED", ActivityCategory.COMMUNITY),
        action("LEVEL_REWARD_CREATED", ActivityCategory.COMMUNITY),
        action("LEVEL_REWARD_REMOVED", ActivityCategory.COMMUNITY),
        action("VIP_CONFIG_UPDATED", ActivityCategory.COMMUNITY),
        action("AI_CONFIG_UPDATED", ActivityCategory.COMMUNITY),
        action("AI_TOKEN_ROTATED", ActivityCategory.COMMUNITY),
        action("AI_TOKEN_REMOVED", ActivityCategory.COMMUNITY),
        action("ECONOMY_CONFIG_UPDATED", ActivityCategory.COMMUNITY),
        action("GUILD_SETTINGS_UPDATED", ActivityCategory.SERVER),
        action("ECONOMY_STORE_ITEM_CREATED", ActivityCategory.SERVER),
        action("ECONOMY_STORE_ITEM_UPDATED", ActivityCategory.SERVER),
        action("ECONOMY_STORE_ITEM_ARCHIVED", ActivityCategory.SERVER),
        action("ECONOMY_BALANCE_ADJUSTED", ActivityCategory.SERVER),
        action("COMMAND_INCIDENTS_STATUS_CHANGED", ActivityCategory.SERVER),
        action("COMMAND_INCIDENT_NOTIFICATION_REQUESTED", ActivityCategory.SERVER),
        action("RECRUITMENT_PENDING_DECISIONS_VIEWED", ActivityCategory.VIEWS),
        action("RECRUITMENT_PENDING_REVIEWS_VIEWED", ActivityCategory.VIEWS),
        action("RECRUITMENT_APPLICATION_VIEWED", ActivityCategory.VIEWS),
        action("RECRUITMENT_APPLICATION_HISTORY_VIEWED", ActivityCategory.VIEWS),
        action("RECRUITMENT_MANAGER_QUEUE_VIEWED", ActivityCategory.VIEWS),
        action("RECRUITMENT_MANAGER_APPLICATION_VIEWED", ActivityCategory.VIEWS),
        action("RECRUITMENT_MANAGER_EVIDENCE_VIEWED", ActivityCategory.VIEWS),
        action("RECRUITMENT_VOTE_TALLY_VIEWED", ActivityCategory.VIEWS),
        action("RECRUITMENT_GRADE_SUMMARY_VIEWED", ActivityCategory.VIEWS),
        action("RECRUITMENT_CANDIDATE_GRADE_VIEWED", ActivityCategory.VIEWS),
        action("RECRUITMENT_CANDIDATE_GRADE_HISTORY_VIEWED", ActivityCategory.VIEWS),
        action("RECRUITMENT_EXAM_BLOCK_REVIEW_VIEWED", ActivityCategory.VIEWS),
        systemAction("COMMUNITY_OWNER_SYNCHRONIZED", ActivityCategory.COMMUNITY),
        systemAction("COMMUNITY_OWNER_UNRESOLVED", ActivityCategory.COMMUNITY),
        systemAction("RECRUITMENT_APPLICATION_AUTO_ARCHIVED", ActivityCategory.RECRUITMENT),
        systemAction("RECRUITMENT_STAGE_AUTO_DECIDED", ActivityCategory.RECRUITMENT),
        systemAction("RECRUITMENT_OBJECTIVE_STAGE_FINALIZED", ActivityCategory.RECRUITMENT),
        systemAction("RECRUITMENT_VOTE_DECISION_FINALIZED", ActivityCategory.RECRUITMENT),
        systemAction("RECRUITMENT_BALLOTS_CONSOLIDATED", ActivityCategory.RECRUITMENT),
        systemAction("RECRUITMENT_EXAM_ATTEMPT_BLOCKED", ActivityCategory.RECRUITMENT),
        systemAction("RECRUITMENT_EXAM_COPY_PREVENTED", ActivityCategory.RECRUITMENT),
        systemAction("RECRUITMENT_EXAM_FOCUS_LOST", ActivityCategory.RECRUITMENT),
        systemAction("PORTARIA_BYPASS_EXPIRED", ActivityCategory.MODERATION),
        systemAction("BACKUP_CREATE_COMPLETED", ActivityCategory.SERVER),
        systemAction("BACKUP_RESTORE_COMPLETED", ActivityCategory.SERVER),
        systemAction("THEME_APPLIED", ActivityCategory.SERVER),
        systemAction("THEME_APPLY_PARTIAL", ActivityCategory.SERVER),
        systemAction("THEME_APPLY_FAILED", ActivityCategory.SERVER),
        systemAction("THEME_RESTORED", ActivityCategory.SERVER),
        systemAction("THEME_RESTORE_PARTIAL", ActivityCategory.SERVER),
        systemAction("THEME_RESTORE_FAILED", ActivityCategory.SERVER)
    );
    private static final List<String> KNOWN_ACTIONS = ACTIONS.keySet().stream().sorted().toList();

    private final CommunityAuthorizationService authorization;
    private final CommunityAuditLogRepository auditLogs;
    private final CommunityTeamRoleRepository roles;
    private final CommunityTeamDemandRepository demands;
    private final UserCommunityStatusRepository memberships;
    private final CommunityDiscordRepository discord;
    private final ObjectMapper objectMapper;
    private CommunityMemberIdentityResolver identities;

    /** Optional so existing unit tests keep their constructor; production always injects it. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setIdentities(CommunityMemberIdentityResolver identities) {
        this.identities = identities;
    }

    public CommunityActivityService(
        CommunityAuthorizationService authorization,
        CommunityAuditLogRepository auditLogs,
        CommunityTeamRoleRepository roles,
        CommunityTeamDemandRepository demands,
        UserCommunityStatusRepository memberships,
        CommunityDiscordRepository discord,
        ObjectMapper objectMapper
    ) {
        this.authorization = authorization;
        this.auditLogs = auditLogs;
        this.roles = roles;
        this.demands = demands;
        this.memberships = memberships;
        this.discord = discord;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true)
    public ActivityPage list(
        Authentication authentication,
        Integer communityId,
        String category,
        Integer actorUserId,
        LocalDateTime from,
        LocalDateTime to,
        String cursor,
        int limit
    ) {
        return list(authentication, communityId, category, actorUserId, from, to, cursor, limit, false);
    }

    @Transactional(readOnly = true)
    public ActivityPage list(
        Authentication authentication, Integer communityId, String category,
        Integer actorUserId, LocalDateTime from, LocalDateTime to, String cursor,
        int limit, boolean systemOnly
    ) {
        CommunityAuthorizationService.CommunityAccessContext actor =
            requireAuditAccess(authentication, communityId);
        validatePeriod(from, to);
        if (systemOnly && actorUserId != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Filtros de autoria incompatíveis");
        }

        int normalizedLimit = limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);
        CursorPosition position = decodeCursor(cursor);
        CategoryFilter categoryFilter = categoryFilter(category);

        List<CommunityAuditLog> found = auditLogs.findCommunityActivity(
            communityId,
            actorUserId,
            from,
            to,
            position == null ? null : position.createdAt(),
            position == null ? null : position.id(),
            categoryFilter.mode(),
            categoryFilter.actions(),
            KNOWN_ACTIONS,
            systemOnly,
            PageRequest.of(0, normalizedLimit + 1)
        );

        boolean hasMore = found.size() > normalizedLimit;
        List<CommunityAuditLog> pageRows = hasMore
            ? found.subList(0, normalizedLimit)
            : found;

        ResolutionContext resolution = resolvePage(actor.community(), pageRows);
        List<ActivityEvent> items = pageRows.stream()
            .map(row -> toEvent(row, resolution))
            .toList();

        String nextCursor = hasMore && !pageRows.isEmpty()
            ? encodeCursor(pageRows.getLast())
            : null;

        return new ActivityPage(items, nextCursor, hasMore);
    }

    @Transactional(readOnly = true)
    public List<ActivityActorOption> listActors(
        Authentication authentication,
        Integer communityId
    ) {
        requireAuditAccess(authentication, communityId);
        List<User> actors = auditLogs.findDistinctActorsByCommunityId(communityId);
        Map<Integer, String> names = communityNames(communityId, actors.stream().map(User::getId).toList());
        return actors.stream()
            .map(user -> new ActivityActorOption(
                user.getId(),
                names.getOrDefault(user.getId(), displayName(user)),
                user.getProfileImageUrl()
            ))
            .sorted(Comparator
                .comparing(ActivityActorOption::displayName, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(ActivityActorOption::userId))
            .toList();
    }

    private CommunityAuthorizationService.CommunityAccessContext requireAuditAccess(
        Authentication authentication,
        Integer communityId
    ) {
        CommunityAuthorizationService.CommunityAccessContext context =
            authorization.resolve(authentication, communityId);
        if (!context.owner() && !context.communityAdmin()) {
            throw new ResponseStatusException(
                HttpStatus.FORBIDDEN,
                "Somente Owner ou Community Admin pode consultar a atividade"
            );
        }
        return context;
    }

    private ResolutionContext resolvePage(
        Community community,
        List<CommunityAuditLog> rows
    ) {
        Map<Long, JsonNode> metadataByAuditId = new HashMap<>();
        Set<Integer> roleIds = new LinkedHashSet<>();
        Set<Integer> demandIds = new LinkedHashSet<>();
        Set<Integer> userIds = new LinkedHashSet<>();
        boolean needsDiscord = false;

        for (CommunityAuditLog row : rows) {
            JsonNode metadata = safeMetadata(row);
            metadataByAuditId.put(row.getId(), metadata);

            switch (Objects.requireNonNullElse(row.getTargetType(), "")) {
                case "TEAM_ROLE" -> addInteger(roleIds, row.getTargetId());
                case "TEAM_DEMAND" -> addInteger(demandIds, row.getTargetId());
                case "USER" -> addInteger(userIds, row.getTargetId());
                case "DISCORD_GUILD" -> needsDiscord = true;
                default -> {
                }
            }

            ActionDefinition definition = ACTIONS.get(row.getAction());
            if (definition == null) {
                continue;
            }

            switch (row.getAction()) {
                case "TEAM_ROLE_CREATED", "TEAM_ROLE_UPDATED" ->
                    addInteger(roleIds, integerField(metadata, "parentRoleId"));
                case "TEAM_DEMAND_CREATED", "TEAM_DEMAND_UPDATED", "TEAM_DEMAND_DELETED" ->
                    roleIds.addAll(integerList(metadata, "roleIds"));
                case "TEAM_MEMBER_ASSIGNED", "TEAM_MEMBER_REMOVED" -> {
                    addInteger(roleIds, integerField(metadata, "roleId"));
                    addInteger(userIds, integerField(metadata, "userId"));
                }
                case "MEMBER_NOTE_CREATED", "MEMBER_NOTE_UPDATED", "MEMBER_NOTE_ARCHIVED" ->
                    addInteger(userIds, integerField(metadata, "memberUserId"));
                default -> {
                }
            }
        }

        Map<Integer, CommunityTeamRole> roleById = new HashMap<>();
        if (!roleIds.isEmpty()) {
            roles.findByCommunityAndIdInOrderByNameAsc(community, roleIds)
                .forEach(role -> roleById.put(role.getId(), role));
        }

        Map<Integer, CommunityTeamDemand> demandById = new HashMap<>();
        if (!demandIds.isEmpty()) {
            demands.findByCommunityAndIdInOrderByNameAsc(community, demandIds)
                .forEach(demand -> demandById.put(demand.getId(), demand));
        }

        Map<Integer, User> userById = new HashMap<>();
        if (!userIds.isEmpty()) {
            for (UserCommunityStatus membership :
                memberships.findAllByCommunityIdAndUserIdIn(community.getId(), userIds)) {
                User user = membership.getUser();
                userById.putIfAbsent(user.getId(), user);
            }
        }

        CommunityDiscord discordLink = needsDiscord
            ? discord.findByCommunity(community).orElse(null)
            : null;

        Map<String, String> labels = targetLabels(community.getId(), rows);
        Set<Integer> named = new LinkedHashSet<>(userById.keySet());
        rows.forEach(row -> { if (row.getActorUser() != null) named.add(row.getActorUser().getId()); });

        return new ResolutionContext(
            metadataByAuditId,
            roleById,
            demandById,
            userById,
            discordLink,
            communityNames(community.getId(), named),
            labels
        );
    }

    private ActivityEvent toEvent(
        CommunityAuditLog row,
        ResolutionContext resolution
    ) {
        ActionDefinition definition = ACTIONS.get(row.getAction());
        ActivityCategory category = definition == null
            ? ActivityCategory.OTHER
            : definition.category();
        User author = row.getActorUser();
        boolean systemGenerated = author == null || (definition != null && definition.systemGenerated());

        ActivityActor actor = author == null
            ? new ActivityActor(null, "Sistema", null)
            : new ActivityActor(author.getId(),
                resolution.nameById().getOrDefault(author.getId(), displayName(author)),
                author.getProfileImageUrl());

        JsonNode metadata = resolution.metadataByAuditId()
            .getOrDefault(row.getId(), objectMapper.createObjectNode());

        ActivityTarget target = target(row, metadata, resolution);
        ActivityDetails details = details(row, metadata, resolution);

        return new ActivityEvent(
            row.getId(),
            row.getAction(),
            category.name(),
            // Stored in UTC; sent with its offset so the browser shows local time.
            row.getCreatedAt() == null ? null : row.getCreatedAt().atOffset(java.time.ZoneOffset.UTC),
            actor,
            target,
            details,
            systemGenerated
        );
    }

    private ActivityTarget target(
        CommunityAuditLog row,
        JsonNode metadata,
        ResolutionContext resolution
    ) {
        String type = row.getTargetType();
        String id = row.getTargetId();
        if (type == null || id == null) {
            return null;
        }

        String label = switch (type) {
            case "TEAM_ROLE" -> roleLabel(integerValue(id), resolution);
            case "TEAM_DEMAND" -> demandLabel(integerValue(id), resolution);
            case "USER" -> userLabel(integerValue(id), resolution);
            case "TEAM_ROLE_ASSIGNMENT" -> {
                Integer roleId = integerField(metadata, "roleId");
                Integer userId = integerField(metadata, "userId");
                yield userLabel(userId, resolution) + " · " + roleLabel(roleId, resolution);
            }
            case "MEMBER_NOTE" -> "Nota interna #" + id;
            case "DISCORD_GUILD" -> discordLabel(id, resolution);
            case "RECRUITMENT" -> resolution.labels().getOrDefault("RECRUITMENT:" + id, "Recrutamento");
            case "RECRUITMENT_APPLICATION", "RECRUITMENT_APPLICATION_STAGE", "RECRUITMENT_CANDIDATE_ATTEMPT" ->
                resolution.labels().getOrDefault("APPLICATION:" + leadingId(id), "uma inscrição");
            case "TEMPORARY_ROLE_GRANT" -> resolution.labels().getOrDefault("TEMP_ROLE:" + id, "um membro");
            case "GUILD_SETTINGS" -> switch (id == null ? "" : id) {
                case "birthday-channel" -> "o canal de aniversário";
                case "birthday-message" -> "a mensagem de aniversário";
                case "ai-channels" -> "os canais da IA";
                case "bump" -> "o Bump";
                case "staff-roles" -> "os cargos da equipe";
                case "vip-roles" -> "os cargos VIP";
                case "portaria" -> "a Portaria";
                case "auto-join" -> "os cargos automáticos";
                case "thread-automations" -> "as automações de tópicos";
                default -> "configurações do servidor";
            };
            case "COMMAND_INCIDENT_GROUP" -> {
                String command = metadata == null ? null : textField(metadata, "commandName");
                yield command == null ? "um erro do Coddy" : "o erro do /" + command;
            }
            case "ECONOMY_STORE_ITEM" -> {
                String itemName = metadata == null ? null : textField(metadata, "itemName");
                yield itemName == null ? "um item" : "o item “" + itemName + "”";
            }
            default -> TARGET_NOUNS.getOrDefault(type, "item administrativo");
        };

        return new ActivityTarget(type, id, label);
    }

    private ActivityDetails details(
        CommunityAuditLog row,
        JsonNode metadata,
        ResolutionContext resolution
    ) {
        if (!ACTIONS.containsKey(row.getAction())) {
            return emptyDetails();
        }

        String capability = null;
        Boolean active = null;
        Integer roleId = null;
        String roleName = null;
        Integer userId = null;
        String userDisplayName = null;
        Integer memberUserId = null;
        String memberDisplayName = null;
        Integer parentRoleId = null;
        String parentRoleName = null;
        List<Integer> roleIds = null;
        List<String> roleNames = null;
        String source = null;

        switch (row.getAction()) {
            case "TEAM_ROLE_CREATED", "TEAM_ROLE_UPDATED" -> {
                parentRoleId = integerField(metadata, "parentRoleId");
                parentRoleName = parentRoleId == null
                    ? null
                    : roleLabel(parentRoleId, resolution);
            }
            case "TEAM_ROLE_ACTIVE_CHANGED" ->
                active = booleanField(metadata, "active");
            case "TEAM_DEMAND_CREATED", "TEAM_DEMAND_UPDATED", "TEAM_DEMAND_DELETED" -> {
                roleIds = integerList(metadata, "roleIds");
                roleNames = roleIds.stream()
                    .map(id -> roleLabel(id, resolution))
                    .toList();
            }
            case "TEAM_MEMBER_ASSIGNED", "TEAM_MEMBER_REMOVED" -> {
                roleId = integerField(metadata, "roleId");
                roleName = roleLabel(roleId, resolution);
                userId = integerField(metadata, "userId");
                userDisplayName = userLabel(userId, resolution);
            }
            case "COMMUNITY_CAPABILITY_GRANTED", "COMMUNITY_CAPABILITY_REVOKED" -> {
                capability = textField(metadata, "capability");
                userId = integerValue(row.getTargetId());
                userDisplayName = userLabel(userId, resolution);
            }
            case "TEAM_ROLE_CAPABILITY_GRANTED", "TEAM_ROLE_CAPABILITY_REVOKED" -> {
                capability = textField(metadata, "capability");
                roleId = integerValue(row.getTargetId());
                roleName = roleLabel(roleId, resolution);
            }
            case "MEMBER_NOTE_CREATED", "MEMBER_NOTE_UPDATED", "MEMBER_NOTE_ARCHIVED" -> {
                memberUserId = integerField(metadata, "memberUserId");
                memberDisplayName = userLabel(memberUserId, resolution);
            }
            case "COMMUNITY_OWNER_SYNCHRONIZED", "COMMUNITY_OWNER_UNRESOLVED" ->
                source = textField(metadata, "source");
            default -> {
            }
        }

        return new ActivityDetails(
            capability,
            active,
            roleId,
            roleName,
            userId,
            userDisplayName,
            memberUserId,
            memberDisplayName,
            parentRoleId,
            parentRoleName,
            roleIds,
            roleNames,
            source
        );
    }

    private ActivityDetails emptyDetails() {
        return new ActivityDetails(
            null, null, null, null, null, null, null, null,
            null, null, null, null, null
        );
    }

    private String roleLabel(Integer roleId, ResolutionContext resolution) {
        if (roleId == null) {
            return "Cargo removido";
        }
        CommunityTeamRole role = resolution.roleById().get(roleId);
        return role == null ? "Cargo removido #" + roleId : role.getName();
    }

    private String demandLabel(Integer demandId, ResolutionContext resolution) {
        if (demandId == null) {
            return "Demanda removida";
        }
        CommunityTeamDemand demand = resolution.demandById().get(demandId);
        return demand == null ? "Demanda removida #" + demandId : demand.getName();
    }

    private String userLabel(Integer userId, ResolutionContext resolution) {
        if (userId == null) {
            return "Usuário";
        }
        User user = resolution.userById().get(userId);
        return user == null ? "Usuário #" + userId
            : resolution.nameById().getOrDefault(userId, displayName(user));
    }

    private String discordLabel(String guildId, ResolutionContext resolution) {
        CommunityDiscord link = resolution.discordLink();
        if (link != null && Objects.equals(String.valueOf(link.getGuildId()), guildId)) {
            return link.getName();
        }
        return "Servidor Discord #" + guildId;
    }

    private JsonNode safeMetadata(CommunityAuditLog row) {
        if (!ACTIONS.containsKey(row.getAction())
            || row.getMetadata() == null
            || row.getMetadata().isBlank()) {
            return objectMapper.createObjectNode();
        }
        try {
            JsonNode parsed = objectMapper.readTree(row.getMetadata());
            return parsed != null && parsed.isObject()
                ? parsed
                : objectMapper.createObjectNode();
        } catch (JsonProcessingException exception) {
            log.warn(
                "Ignoring malformed Community audit metadata: communityId={}, auditId={}, action={}",
                row.getCommunity().getId(),
                row.getId(),
                row.getAction()
            );
            return objectMapper.createObjectNode();
        }
    }

    private CategoryFilter categoryFilter(String rawCategory) {
        if (rawCategory == null || rawCategory.isBlank()) {
            return new CategoryFilter("ALL", List.of(EMPTY_ACTION_SENTINEL));
        }

        final ActivityCategory category;
        try {
            category = ActivityCategory.valueOf(
                rawCategory.trim().toUpperCase(Locale.ROOT)
            );
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Categoria de atividade inválida"
            );
        }

        if (category == ActivityCategory.OTHER) {
            return new CategoryFilter("OTHER", List.of(EMPTY_ACTION_SENTINEL));
        }

        List<String> actions = ACTIONS.entrySet().stream()
            .filter(entry -> entry.getValue().category() == category)
            .map(Map.Entry::getKey)
            .sorted()
            .toList();

        return new CategoryFilter(
            "INCLUDE",
            actions.isEmpty() ? List.of(EMPTY_ACTION_SENTINEL) : actions
        );
    }

    private void validatePeriod(LocalDateTime from, LocalDateTime to) {
        if (from != null && to != null && from.isAfter(to)) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Período de atividade inválido"
            );
        }
    }

    private CursorPosition decodeCursor(String rawCursor) {
        if (rawCursor == null || rawCursor.isBlank()) {
            return null;
        }
        try {
            String decoded = new String(
                Base64.getUrlDecoder().decode(rawCursor.trim()),
                StandardCharsets.UTF_8
            );
            int separator = decoded.lastIndexOf('|');
            if (separator <= 0 || separator == decoded.length() - 1) {
                throw new IllegalArgumentException();
            }
            LocalDateTime createdAt = LocalDateTime.parse(decoded.substring(0, separator));
            long id = Long.parseLong(decoded.substring(separator + 1));
            if (id <= 0) {
                throw new IllegalArgumentException();
            }
            return new CursorPosition(createdAt, id);
        } catch (RuntimeException exception) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Cursor de atividade inválido"
            );
        }
    }

    private String encodeCursor(CommunityAuditLog row) {
        String payload = row.getCreatedAt() + "|" + row.getId();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(
            payload.getBytes(StandardCharsets.UTF_8)
        );
    }

    private Integer integerField(JsonNode metadata, String field) {
        JsonNode value = metadata.get(field);
        return value != null && value.canConvertToInt() ? value.intValue() : null;
    }

    private Boolean booleanField(JsonNode metadata, String field) {
        JsonNode value = metadata.get(field);
        return value != null && value.isBoolean() ? value.booleanValue() : null;
    }

    private String textField(JsonNode metadata, String field) {
        JsonNode value = metadata.get(field);
        return value != null && value.isTextual() ? value.textValue() : null;
    }

    private List<Integer> integerList(JsonNode metadata, String field) {
        JsonNode value = metadata.get(field);
        if (value == null || !value.isArray()) {
            return List.of();
        }
        List<Integer> result = new ArrayList<>();
        value.forEach(item -> {
            if (item.canConvertToInt()) {
                result.add(item.intValue());
            }
        });
        return List.copyOf(result);
    }

    private Integer integerValue(String value) {
        if (value == null) {
            return null;
        }
        try {
            return Integer.valueOf(value);
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private void addInteger(Collection<Integer> values, String raw) {
        addInteger(values, integerValue(raw));
    }

    private void addInteger(Collection<Integer> values, Integer value) {
        if (value != null) {
            values.add(value);
        }
    }

    /** Readable nouns for targets without their own lookup (never raw codes or ids). */
    private static final Map<String, String> TARGET_NOUNS = Map.ofEntries(
        Map.entry("DISCORD_THEME", "um tema"),
        Map.entry("THEME_APPLICATION", "um tema"),
        Map.entry("THEME_SCHEDULE", "a programação de um tema"),
        Map.entry("RAFFLE", "um sorteio"),
        Map.entry("GUILD_FORM", "um formulário"),
        Map.entry("GUILD_FORM_RESPONSE", "uma resposta de formulário"),
        Map.entry("MESSAGE_TEMPLATE", "um modelo de mensagem"),
        Map.entry("MESSAGE_SCHEDULE", "uma mensagem agendada"),
        Map.entry("BACKUP_SNAPSHOT", "um backup"),
        Map.entry("BACKUP_RESTORE", "uma restauração de backup"),
        Map.entry("RECRUITMENT_STAGE", "uma etapa do recrutamento"),
        Map.entry("RECRUITMENT_STAGE_DECIDER", "uma etapa do recrutamento"),
        Map.entry("RECRUITMENT_STAGE_REVIEWER", "uma etapa do recrutamento"),
        Map.entry("RECRUITMENT_EXAM_REVIEW", "uma prova do recrutamento"),
        Map.entry("RECRUITMENT_OBJECTIVE_GRADE", "uma prova do recrutamento")
    );

    private JdbcTemplate jdbc;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setJdbc(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** "12:34" → "12" (application-stage targets carry the application first). */
    private static String leadingId(String id) {
        int colon = id.indexOf(':');
        return colon < 0 ? id : id.substring(0, colon);
    }

    /**
     * Names for recruitment processes, applications (candidate) and temporary role grants
     * (member), always scoped to this Community.
     */
    private Map<String, String> targetLabels(Integer communityId, List<CommunityAuditLog> rows) {
        Map<String, String> labels = new HashMap<>();
        if (jdbc == null) return labels;
        Set<Long> processes = new LinkedHashSet<>();
        Set<Long> applications = new LinkedHashSet<>();
        Set<Long> grants = new LinkedHashSet<>();
        for (CommunityAuditLog row : rows) {
            String type = row.getTargetType();
            String id = row.getTargetId();
            if (type == null || id == null) continue;
            Long value = longValue("RECRUITMENT_APPLICATION_STAGE".equals(type)
                || "RECRUITMENT_CANDIDATE_ATTEMPT".equals(type) ? leadingId(id) : id);
            if (value == null) continue;
            switch (type) {
                case "RECRUITMENT" -> processes.add(value);
                case "RECRUITMENT_APPLICATION", "RECRUITMENT_APPLICATION_STAGE",
                     "RECRUITMENT_CANDIDATE_ATTEMPT" -> applications.add(value);
                case "TEMPORARY_ROLE_GRANT" -> grants.add(value);
                default -> { }
            }
        }
        var named = new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(jdbc);
        if (!processes.isEmpty()) {
            named.query("SELECT id,title FROM recruitment_processes WHERE community_id=:c AND id IN (:ids)",
                new org.springframework.jdbc.core.namedparam.MapSqlParameterSource("c", communityId)
                    .addValue("ids", processes),
                rs -> { labels.put("RECRUITMENT:" + rs.getLong("id"), rs.getString("title")); });
        }
        if (!applications.isEmpty()) {
            Map<Long, Integer> candidates = new HashMap<>();
            named.query("SELECT id,candidate_user_id FROM recruitment_applications WHERE community_id=:c AND id IN (:ids)",
                new org.springframework.jdbc.core.namedparam.MapSqlParameterSource("c", communityId)
                    .addValue("ids", applications),
                rs -> { candidates.put(rs.getLong("id"), rs.getInt("candidate_user_id")); });
            Map<Integer, String> names = communityNames(communityId, candidates.values());
            candidates.forEach((application, user) -> labels.put("APPLICATION:" + application,
                "a inscrição de " + names.getOrDefault(user, "um candidato")));
        }
        if (!grants.isEmpty()) {
            Map<Long, Integer> owners = new HashMap<>();
            named.query("""
                    SELECT g.id,ud.user_id FROM user_temp_roles g
                    JOIN community_discord cd ON cd.id=g.disc_community_id AND cd.community_id=:c
                    JOIN user_discord ud ON ud.id=g.disc_user_id
                    WHERE g.id IN (:ids)
                    """,
                new org.springframework.jdbc.core.namedparam.MapSqlParameterSource("c", communityId)
                    .addValue("ids", grants),
                rs -> { owners.put(rs.getLong("id"), rs.getInt("user_id")); });
            Map<Integer, String> names = communityNames(communityId, owners.values());
            owners.forEach((grant, user) -> labels.put("TEMP_ROLE:" + grant, names.getOrDefault(user, "um membro")));
        }
        return labels;
    }

    private static Long longValue(String raw) {
        try {
            return raw == null ? null : Long.valueOf(raw.trim());
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    /** Names as shown in this Community (Discord identity), never the platform account names. */
    private Map<Integer, String> communityNames(Integer communityId, Collection<Integer> userIds) {
        Map<Integer, String> names = new HashMap<>();
        if (identities == null || userIds.isEmpty()) return names;
        identities.resolve(communityId, userIds).forEach((id, identity) -> names.put(id, identity.displayName()));
        return names;
    }

    private String displayName(User user) {
        if (user.getDisplayName() != null && !user.getDisplayName().isBlank()) {
            return user.getDisplayName();
        }
        if (user.getUsername() != null && !user.getUsername().isBlank()) {
            return user.getUsername();
        }
        return "Usuário #" + user.getId();
    }

    private static Map.Entry<String, ActionDefinition> action(
        String action,
        ActivityCategory category
    ) {
        return Map.entry(action, new ActionDefinition(category, false));
    }

    private static Map.Entry<String, ActionDefinition> systemAction(
        String action,
        ActivityCategory category
    ) {
        return Map.entry(action, new ActionDefinition(category, true));
    }

    private enum ActivityCategory {
        TEAM,
        ACCESS,
        NOTES,
        RECRUITMENT,
        MODERATION,
        SERVER,
        COMMUNITY,
        VIEWS,
        OTHER
    }

    private record ActionDefinition(
        ActivityCategory category,
        boolean systemGenerated
    ) {}

    private record CategoryFilter(
        String mode,
        List<String> actions
    ) {}

    private record CursorPosition(
        LocalDateTime createdAt,
        Long id
    ) {}

    private record ResolutionContext(
        Map<Long, JsonNode> metadataByAuditId,
        Map<Integer, CommunityTeamRole> roleById,
        Map<Integer, CommunityTeamDemand> demandById,
        Map<Integer, User> userById,
        CommunityDiscord discordLink,
        Map<Integer, String> nameById,
        Map<String, String> labels
    ) {}
}
