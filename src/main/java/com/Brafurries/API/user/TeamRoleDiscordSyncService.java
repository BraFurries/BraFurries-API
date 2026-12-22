package com.Brafurries.API.user;

import com.Brafurries.API.entity.community.Community;
import com.Brafurries.API.entity.community.CommunityAuditLog;
import com.Brafurries.API.entity.community.CommunityTeamRole;
import com.Brafurries.API.entity.user.UserCommunityStatus;
import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.Brafurries.API.repository.community.CommunityDiscordRepository;
import com.Brafurries.API.repository.community.CommunityTeamRoleRepository;
import com.Brafurries.API.repository.user.UserCommunityStatusRepository;
import com.Brafurries.API.user.GuildManagementAccessService.AuthorizedGuild;
import com.Brafurries.API.user.dto.TeamRoleDiscordSyncDtos.Divergence;
import com.Brafurries.API.user.dto.TeamRoleDiscordSyncDtos.DivergenceReport;
import com.Brafurries.API.user.dto.TeamRoleDiscordSyncDtos.LinkRequest;
import com.Brafurries.API.user.dto.TeamRoleDiscordSyncDtos.MemberSyncItem;
import com.Brafurries.API.user.dto.TeamRoleDiscordSyncDtos.LinkedDiscordRole;
import com.Brafurries.API.user.dto.TeamRoleDiscordSyncDtos.RoleLinks;
import com.Brafurries.API.user.dto.TeamRoleDiscordSyncDtos.SyncCounts;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Keeps Discord roles linked to internal Community Team roles in sync.
 *
 * The API is the only writer of {@code desired}; Coddy applies the effect and only
 * moves sync_status/version through a CAS lease. Members that hold the Discord
 * role without an internal role never get a row and are only reported.
 */
@Service
public class TeamRoleDiscordSyncService {
    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;
    private final CommunityTeamRoleRepository roleRepository;
    private final CommunityDiscordRepository communityDiscordRepository;
    private final UserCommunityStatusRepository membershipRepository;
    private final CommunityAuthorizationService authorization;
    private final GuildManagementAccessService guildAccess;
    private final CoddyGuildManagementClient coddyClient;
    private final CommunityAuditLogRepository auditRepository;

    public TeamRoleDiscordSyncService(
        JdbcTemplate jdbc,
        CommunityTeamRoleRepository roleRepository,
        CommunityDiscordRepository communityDiscordRepository,
        UserCommunityStatusRepository membershipRepository,
        CommunityAuthorizationService authorization,
        GuildManagementAccessService guildAccess,
        CoddyGuildManagementClient coddyClient,
        CommunityAuditLogRepository auditRepository
    ) {
        this.jdbc = jdbc;
        this.named = new NamedParameterJdbcTemplate(jdbc);
        this.roleRepository = roleRepository;
        this.communityDiscordRepository = communityDiscordRepository;
        this.membershipRepository = membershipRepository;
        this.authorization = authorization;
        this.guildAccess = guildAccess;
        this.coddyClient = coddyClient;
        this.auditRepository = auditRepository;
    }

    /** A Discord account × Discord role inside one guild. */
    record Target(long guildId, long discordUserId, long discordRoleId) { }

    record ExistingRow(long id, Target target, Integer userId, boolean desired) { }

    /** A Discord role whose link to an internal role was removed. */
    record Released(long guildId, long discordRoleId) {
        boolean matches(Target target) {
            return target.guildId() == guildId && target.discordRoleId() == discordRoleId;
        }
    }

    /** What the database must change for one recomputation. Pure, see {@link #plan}. */
    record Plan(
        Map<Target, Integer> inserts,
        Map<Long, Integer> activate,
        Map<Long, Integer> owner,
        Set<Long> deactivate,
        Set<Long> release
    ) {
        boolean isEmpty() {
            return inserts.isEmpty() && activate.isEmpty() && owner.isEmpty()
                && deactivate.isEmpty() && release.isEmpty();
        }
    }

    // ------------------------------------------------------------------ admin

    static final int MAX_LINKS_PER_ROLE = 10;

    @Transactional(readOnly = true)
    public List<RoleLinks> listLinks(Authentication auth, Integer communityId) {
        var actor = authorization.requireCapability(auth, communityId, CommunityCapability.TEAM_VIEW);
        Integer id = actor.community().getId();
        Map<String, SyncCounts> counts = new HashMap<>();
        jdbc.query("""
                SELECT guild_id,discord_role_id,
                       SUM(sync_status='APPLIED') AS applied,
                       SUM(sync_status IN ('PENDING','PROCESSING')) AS pending,
                       SUM(sync_status='FAILED') AS failed
                FROM community_team_discord_role_sync
                WHERE community_id=? AND desired=1
                GROUP BY guild_id,discord_role_id
                """,
            rs -> {
                counts.put(rs.getLong("guild_id") + ":" + rs.getLong("discord_role_id"),
                    new SyncCounts(rs.getLong("applied"), rs.getLong("pending"), rs.getLong("failed")));
            },
            id);
        Map<Integer, List<LinkedDiscordRole>> byRole = new LinkedHashMap<>();
        jdbc.query("""
                SELECT role_id,guild_id,discord_role_id,is_sensitive FROM community_team_role_discord_roles
                WHERE community_id=? ORDER BY role_id,created_at,discord_role_id
                """,
            rs -> {
                long guild = rs.getLong("guild_id");
                long role = rs.getLong("discord_role_id");
                byRole.computeIfAbsent(rs.getInt("role_id"), k -> new ArrayList<>())
                    .add(new LinkedDiscordRole(String.valueOf(guild), String.valueOf(role),
                        rs.getBoolean("is_sensitive"),
                        counts.getOrDefault(guild + ":" + role, new SyncCounts(0, 0, 0))));
            },
            id);
        Map<Integer, Long> ambiguous = ambiguousMembersByRole(id);
        return byRole.entrySet().stream()
            .map(e -> new RoleLinks(e.getKey(), List.copyOf(e.getValue()), ambiguous.getOrDefault(e.getKey(), 0L)))
            .toList();
    }

    /** Assignees with more than one Discord account on the same user receive nothing (no guessing). */
    private Map<Integer, Long> ambiguousMembersByRole(Integer communityId) {
        Map<Integer, Long> result = new HashMap<>();
        jdbc.query("""
                SELECT a.role_id,COUNT(*) AS members FROM community_team_role_assignments a
                JOIN (SELECT user_id FROM user_discord WHERE discord_user_id>0
                      GROUP BY user_id HAVING COUNT(*)>1) multi ON multi.user_id=a.user_id
                WHERE a.community_id=?
                GROUP BY a.role_id
                """,
            rs -> { result.put(rs.getInt("role_id"), rs.getLong("members")); }, communityId);
        return result;
    }

    @Transactional
    public RoleLinks addLink(Authentication auth, Integer communityId, Integer roleId, LinkRequest request) {
        if (request == null || request.discordRoleId() == null) throw invalid("Cargo do Discord obrigatório");
        var actor = authorization.requireTeamTarget(
            auth, communityId, CommunityCapability.TEAM_MANAGE_STRUCTURE, roleId);
        Community community = actor.community();
        requireRole(community, roleId);
        var guildLink = communityDiscordRepository.findByCommunityIds(List.of(community.getId())).stream()
            .filter(link -> Boolean.TRUE.equals(link.getActive()))
            .findFirst()
            .orElseThrow(() -> conflict("A comunidade não tem servidor Discord ativo"));
        String guildId = String.valueOf(guildLink.getGuildId());

        // A link grants a Discord role through every future assignment, so the
        // actor must also manage the guild on Discord (checked live by Coddy).
        AuthorizedGuild guild = guildAccess.authorize(auth, guildId);
        long discordRoleId = Long.parseLong(request.discordRoleId());
        boolean sensitive = requireLinkableRole(guild, request.discordRoleId());
        if (sensitive) {
            // Administrative Discord permissions: Community admin or owner only, explicitly confirmed.
            requireSensitiveAuthority(actor);
            if (!Boolean.TRUE.equals(request.confirmSensitive())) {
                throw conflict("Este cargo do Discord tem permissões administrativas. Confirme para vincular.");
            }
        }

        lockRoleLinks(community.getId(), roleId);
        Integer existing = jdbc.queryForObject("""
                SELECT COUNT(*) FROM community_team_role_discord_roles
                WHERE community_id=? AND role_id=? AND guild_id=? AND discord_role_id=?
                """, Integer.class, community.getId(), roleId, guildLink.getGuildId(), discordRoleId);
        if (existing != null && existing > 0) return linksOf(community.getId(), roleId);
        Integer total = jdbc.queryForObject(
            "SELECT COUNT(*) FROM community_team_role_discord_roles WHERE community_id=? AND role_id=?",
            Integer.class, community.getId(), roleId);
        if (total != null && total >= MAX_LINKS_PER_ROLE) {
            throw invalid("Um cargo interno pode ter no máximo " + MAX_LINKS_PER_ROLE + " cargos do Discord");
        }
        Integer actorId = actor.user() == null ? null : actor.user().getId();
        jdbc.update("""
                INSERT INTO community_team_role_discord_roles
                  (community_id,role_id,guild_id,discord_role_id,created_by_user_id,
                   is_sensitive,sensitive_confirmed_at,sensitive_confirmed_by_user_id)
                VALUES (?,?,?,?,?,?,CASE WHEN ?=1 THEN UTC_TIMESTAMP(6) END,CASE WHEN ?=1 THEN ? END)
                """, community.getId(), roleId, guildLink.getGuildId(), discordRoleId, actorId,
            sensitive ? 1 : 0, sensitive ? 1 : 0, sensitive ? 1 : 0, actorId);

        recomputeUsers(community.getId(), assigneesOf(community.getId(), roleId));
        audit(actor, "TEAM_ROLE_DISCORD_LINKED", roleId,
            "{\"guildId\":\"" + guildId + "\",\"discordRoleId\":\"" + discordRoleId
                + "\",\"sensitive\":" + sensitive + "}");
        return linksOf(community.getId(), roleId);
    }

    @Transactional
    public RoleLinks removeLink(Authentication auth, Integer communityId, Integer roleId, String discordRoleIdValue) {
        var actor = authorization.requireTeamTarget(
            auth, communityId, CommunityCapability.TEAM_MANAGE_STRUCTURE, roleId);
        Community community = actor.community();
        requireRole(community, roleId);
        if (discordRoleIdValue == null || !discordRoleIdValue.matches("[1-9]\\d{0,18}")) {
            throw invalid("Cargo do Discord inválido");
        }
        long discordRoleId = Long.parseLong(discordRoleIdValue);
        lockRoleLinks(community.getId(), roleId);
        List<Long> guilds = jdbc.queryForList("""
                SELECT guild_id FROM community_team_role_discord_roles
                WHERE community_id=? AND role_id=? AND discord_role_id=?
                """, Long.class, community.getId(), roleId, discordRoleId);
        for (Long guildId : guilds) {
            jdbc.update("""
                    DELETE FROM community_team_role_discord_roles
                    WHERE community_id=? AND role_id=? AND guild_id=? AND discord_role_id=?
                    """, community.getId(), roleId, guildId, discordRoleId);
            releaseUnlinkedTargets(community.getId(), guildId, discordRoleId, roleId);
            audit(actor, "TEAM_ROLE_DISCORD_UNLINKED", roleId,
                "{\"guildId\":\"" + guildId + "\",\"discordRoleId\":\"" + discordRoleId + "\"}");
        }
        return linksOf(community.getId(), roleId);
    }

    @Transactional(readOnly = true)
    public List<MemberSyncItem> memberStatus(Authentication auth, Integer communityId, Integer userId) {
        var actor = authorization.requireCapability(auth, communityId, CommunityCapability.MEMBERS_VIEW);
        return jdbc.query("""
                SELECT guild_id,discord_user_id,discord_role_id,desired,sync_status,
                       last_error_code,applied_at,updated_at
                FROM community_team_discord_role_sync
                WHERE community_id=? AND user_id=?
                ORDER BY desired DESC,discord_role_id,discord_user_id
                """,
            (rs, i) -> new MemberSyncItem(
                String.valueOf(rs.getLong("guild_id")),
                String.valueOf(rs.getLong("discord_user_id")),
                String.valueOf(rs.getLong("discord_role_id")),
                rs.getBoolean("desired"),
                rs.getString("sync_status"),
                rs.getString("last_error_code"),
                rs.getObject("applied_at", LocalDateTime.class),
                rs.getObject("updated_at", LocalDateTime.class)),
            actor.community().getId(), userId);
    }

    /** Report only: holders of a linked Discord role with no internal role that requires it. */
    @Transactional(readOnly = true)
    public DivergenceReport divergences(Authentication auth, Integer communityId, Integer roleId,
                                        String discordRoleIdValue) {
        var actor = authorization.requireTeamTarget(
            auth, communityId, CommunityCapability.TEAM_MANAGE_STRUCTURE, roleId);
        requireRole(actor.community(), roleId);
        if (discordRoleIdValue == null || !discordRoleIdValue.matches("[1-9]\\d{0,18}")) {
            throw invalid("Cargo do Discord inválido");
        }
        long discordRoleId = Long.parseLong(discordRoleIdValue);
        List<Long> linkedGuilds = jdbc.queryForList("""
                SELECT guild_id FROM community_team_role_discord_roles
                WHERE community_id=? AND role_id=? AND discord_role_id=?
                """, Long.class, actor.community().getId(), roleId, discordRoleId);
        if (linkedGuilds.isEmpty()) throw notFound("Cargo do Discord não vinculado a este cargo");
        long guildIdValue = linkedGuilds.getFirst();
        String guildId = String.valueOf(guildIdValue);
        AuthorizedGuild guild = guildAccess.authorize(auth, guildId);
        JsonNode response = coddyClient.roleHolders(guildId, guild.discordUserId(), discordRoleIdValue);
        Set<Long> holders = new HashSet<>();
        JsonNode ids = response.path("memberIds");
        if (!ids.isArray()) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Resposta inválida do Coddy");
        ids.forEach(node -> holders.add(Long.parseLong(node.asText())));

        Set<Long> desired = new HashSet<>(jdbc.queryForList("""
                SELECT discord_user_id FROM community_team_discord_role_sync
                WHERE community_id=? AND guild_id=? AND discord_role_id=? AND desired=1
                """, Long.class, actor.community().getId(), guildIdValue, discordRoleId));
        List<Long> extra = holders.stream().filter(id -> !desired.contains(id)).sorted().toList();
        Map<Long, Divergence> byDiscord = new LinkedHashMap<>();
        extra.forEach(id -> byDiscord.put(id, new Divergence(String.valueOf(id), null, null)));
        if (!extra.isEmpty()) {
            // Holders' current Discord identity, not the platform account names.
            named.query("""
                    SELECT ud.discord_user_id,ud.user_id AS id,
                           COALESCE((SELECT NULLIF(TRIM(m.display_name),'') FROM user_community_status m
                                      WHERE m.user_id=ud.user_id AND m.community_id=:community
                                      ORDER BY m.id LIMIT 1),
                                    NULLIF(TRIM(ud.display_name),''),NULLIF(TRIM(ud.username),'')) AS name
                    FROM user_discord ud
                    WHERE ud.discord_user_id IN (:ids)
                    """,
                new MapSqlParameterSource("ids", extra).addValue("community", actor.community().getId()),
                rs -> {
                    long id = rs.getLong("discord_user_id");
                    byDiscord.put(id, new Divergence(String.valueOf(id), rs.getInt("id"), rs.getString("name")));
                });
        }
        return new DivergenceReport(guildId, discordRoleIdValue,
            List.copyOf(byDiscord.values()));
    }

    // ------------------------------------------------------- recomputation

    /**
     * Serialises recomputations for one member. Call before mutating that member's
     * assignments so the row lock is taken X-first (no S→X upgrade from the FK check).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockMember(Integer communityId, Integer userId) {
        jdbc.query("SELECT id FROM user_community_status WHERE community_id=? AND user_id=? FOR UPDATE",
            rs -> { }, communityId, userId);
    }

    /** Recomputes desired state for members of one Community, inside the caller's transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recomputeUsers(Integer communityId, Collection<Integer> userIds) {
        recompute(communityId, userIds, null);
    }

    private void recompute(Integer communityId, Collection<Integer> userIds, Released released) {
        if (userIds == null || userIds.isEmpty()) return;
        List<Integer> users = userIds.stream().filter(Objects::nonNull).distinct().sorted().toList();
        if (users.isEmpty()) return;
        for (Integer userId : users) lockMember(communityId, userId);

        Set<Integer> eligible = eligibleUsers(communityId, users);
        Map<Long, Integer> accounts = accountsOf(users);
        List<long[]> links = desiredLinks(communityId, eligible);
        List<ExistingRow> existing = existingRows(communityId, users, accounts.keySet());

        // Current owner of every Discord account touched by an existing row.
        Set<Long> rowAccounts = new HashSet<>();
        existing.forEach(row -> rowAccounts.add(row.target().discordUserId()));
        rowAccounts.removeAll(accounts.keySet());
        Map<Long, Integer> owners = new HashMap<>(accounts);
        owners.putAll(ownersOf(rowAccounts));

        Plan plan = plan(Set.copyOf(users), links, accounts, owners, existing, released);
        apply(communityId, plan);
    }

    /** Linked (guild, discordRole) pairs required for every eligible user: {userId, guildId, roleId}. */
    private List<long[]> desiredLinks(Integer communityId, Set<Integer> eligible) {
        if (eligible.isEmpty()) return List.of();
        return named.query("""
                SELECT a.user_id,l.guild_id,l.discord_role_id
                FROM community_team_role_assignments a
                JOIN community_team_roles r ON r.community_id=a.community_id AND r.id=a.role_id
                JOIN community_team_role_discord_roles l ON l.community_id=a.community_id AND l.role_id=a.role_id
                JOIN community_discord cd ON cd.community_id=l.community_id
                     AND cd.guild_id=l.guild_id AND cd.active=1
                WHERE a.community_id=:community AND a.user_id IN (:users)
                  AND r.active=1
                LOCK IN SHARE MODE
                """,
            new MapSqlParameterSource("community", communityId).addValue("users", eligible),
            (rs, i) -> new long[]{rs.getInt(1), rs.getLong(2), rs.getLong(3)});
    }

    private Set<Integer> eligibleUsers(Integer communityId, List<Integer> users) {
        Map<Integer, List<UserCommunityStatus>> byUser = new HashMap<>();
        membershipRepository.findAllByCommunityIdAndUserIdIn(communityId, users)
            .forEach(status -> byUser.computeIfAbsent(status.getUser().getId(), k -> new ArrayList<>()).add(status));
        Set<Integer> result = new HashSet<>();
        byUser.forEach((userId, rows) -> {
            if (rows.size() != 1) return;
            UserCommunityStatus membership = rows.getFirst();
            if (authorization.isAuthorizationEligibleMembership(membership) || platformActive(membership)) {
                result.add(userId);
            }
        });
        return result;
    }

    /**
     * Same membership rule the platform already uses to grant site access from team roles
     * (PlatformAuthorizationService, Drive, access invites): present, not banned and either
     * no approval required or approved. Legacy memberships with approval_required NULL but
     * approved=1 are active here, so Discord follows what the site already grants.
     */
    static boolean platformActive(UserCommunityStatus membership) {
        return Boolean.TRUE.equals(membership.getIsPresent())
            && !Boolean.TRUE.equals(membership.getBanned())
            && (Boolean.FALSE.equals(membership.getApprovalRequired())
                || Boolean.TRUE.equals(membership.getApproved()));
    }

    private Map<Long, Integer> accountsOf(Collection<Integer> users) {
        Map<Long, Integer> result = new HashMap<>();
        named.query("SELECT discord_user_id,user_id FROM user_discord WHERE user_id IN (:users) AND discord_user_id>0",
            new MapSqlParameterSource("users", users),
            rs -> { result.put(rs.getLong(1), rs.getInt(2)); });
        return result;
    }

    private Map<Long, Integer> ownersOf(Collection<Long> discordUserIds) {
        Map<Long, Integer> result = new HashMap<>();
        if (discordUserIds.isEmpty()) return result;
        named.query("SELECT discord_user_id,user_id FROM user_discord WHERE discord_user_id IN (:ids)",
            new MapSqlParameterSource("ids", discordUserIds),
            rs -> { result.put(rs.getLong(1), rs.getInt(2)); });
        return result;
    }

    private List<ExistingRow> existingRows(Integer communityId, List<Integer> users, Collection<Long> accounts) {
        var params = new MapSqlParameterSource("community", communityId).addValue("users", users);
        String accountFilter = "";
        if (!accounts.isEmpty()) {
            accountFilter = " OR discord_user_id IN (:accounts)";
            params.addValue("accounts", accounts);
        }
        return named.query("""
                SELECT id,guild_id,discord_user_id,discord_role_id,user_id,desired
                FROM community_team_discord_role_sync
                WHERE community_id=:community AND (user_id IN (:users)""" + accountFilter + """
                )
                ORDER BY id FOR UPDATE
                """,
            params,
            (rs, i) -> new ExistingRow(
                rs.getLong("id"),
                new Target(rs.getLong("guild_id"), rs.getLong("discord_user_id"), rs.getLong("discord_role_id")),
                (Integer) rs.getObject("user_id", Integer.class),
                rs.getBoolean("desired")));
    }

    /**
     * Pure planning step.
     *
     * @param scope   users being recomputed
     * @param links   {userId, guildId, discordRoleId} required by eligible users' linked active roles
     * @param accounts Discord accounts of users in scope → owner
     * @param owners  current owner of every account referenced by {@code existing} (absent = unlinked)
     * @param released Discord role whose link was just removed: rows that lose it are released
     *                 (no longer managed, role kept on Discord) instead of scheduled for removal
     */
    static Plan plan(
        Set<Integer> scope,
        List<long[]> links,
        Map<Long, Integer> accounts,
        Map<Long, Integer> owners,
        List<ExistingRow> existing,
        Released released
    ) {
        Map<Target, Integer> desired = new LinkedHashMap<>();
        Map<Integer, List<Long>> accountsByUser = new HashMap<>();
        accounts.forEach((account, user) -> accountsByUser.computeIfAbsent(user, k -> new ArrayList<>()).add(account));
        accountsByUser.values().forEach(list -> list.sort(Long::compare));
        for (long[] link : links) {
            int user = (int) link[0];
            List<Long> own = accountsByUser.getOrDefault(user, List.of());
            // Only the member's own, single Discord account. Several legacy accounts on
            // one user are ambiguous for permissions this sensitive: grant nothing.
            if (own.size() != 1) continue;
            desired.putIfAbsent(new Target(link[1], own.getFirst(), link[2]), user);
        }

        Map<Target, Integer> inserts = new LinkedHashMap<>(desired);
        Map<Long, Integer> activate = new LinkedHashMap<>();
        Map<Long, Integer> owner = new LinkedHashMap<>();
        Set<Long> deactivate = new java.util.LinkedHashSet<>();
        Set<Long> release = new java.util.LinkedHashSet<>();
        for (ExistingRow row : existing) {
            Integer wanted = desired.get(row.target());
            inserts.remove(row.target());
            if (wanted != null) {
                if (!row.desired()) activate.put(row.id(), wanted);
                else if (!Objects.equals(row.userId(), wanted)) owner.put(row.id(), wanted);
                continue;
            }
            Integer currentOwner = owners.get(row.target().discordUserId());
            if (currentOwner != null && !scope.contains(currentOwner)) {
                // Account now belongs to someone else (identity merge); their own
                // recomputation decides. Never strip a role on their behalf.
                continue;
            }
            if (!row.desired()) continue;
            if (released != null && released.matches(row.target())) release.add(row.id());
            else deactivate.add(row.id());
        }
        return new Plan(inserts, activate, owner, deactivate, release);
    }

    private void apply(Integer communityId, Plan plan) {
        if (plan.isEmpty()) return;
        plan.inserts().forEach((target, user) -> jdbc.update("""
                INSERT INTO community_team_discord_role_sync
                  (community_id,guild_id,discord_user_id,discord_role_id,user_id,desired,sync_status)
                VALUES (?,?,?,?,?,1,'PENDING')
                """, communityId, target.guildId(), target.discordUserId(), target.discordRoleId(), user));
        plan.activate().forEach((id, user) -> jdbc.update("""
                UPDATE community_team_discord_role_sync
                SET desired=1,user_id=?,sync_status='PENDING',last_error_code=NULL,version=version+1
                WHERE id=? AND community_id=?
                """, user, id, communityId));
        plan.owner().forEach((id, user) -> jdbc.update(
            "UPDATE community_team_discord_role_sync SET user_id=? WHERE id=? AND community_id=?",
            user, id, communityId));
        plan.deactivate().forEach(id -> jdbc.update("""
                UPDATE community_team_discord_role_sync
                SET desired=0,sync_status='PENDING',last_error_code=NULL,version=version+1
                WHERE id=? AND community_id=?
                """, id, communityId));
        // Unlinking stops managing: the row disappears and Coddy never removes the role.
        plan.release().forEach(id -> jdbc.update(
            "DELETE FROM community_team_discord_role_sync WHERE id=? AND community_id=?", id, communityId));
    }

    /**
     * After a link is removed or replaced: users who no longer need the old Discord role are
     * released (rows deleted, role kept on Discord); users still requiring it through another
     * linked role keep it.
     */
    private void releaseUnlinkedTargets(Integer communityId, Long guildId, Long discordRoleId, Integer roleId) {
        Set<Integer> users = new HashSet<>(jdbc.queryForList("""
                SELECT DISTINCT user_id FROM community_team_discord_role_sync
                WHERE community_id=? AND guild_id=? AND discord_role_id=? AND user_id IS NOT NULL
                """, Integer.class, communityId, guildId, discordRoleId));
        users.addAll(assigneesOf(communityId, roleId));
        recompute(communityId, users, new Released(guildId, discordRoleId));
        // Rows of unlinked accounts (user_id cleared by a merge) are released as well.
        if (!stillLinked(communityId, guildId, discordRoleId)) {
            jdbc.update("""
                    DELETE FROM community_team_discord_role_sync
                    WHERE community_id=? AND guild_id=? AND discord_role_id=?
                    """, communityId, guildId, discordRoleId);
        }
    }

    private boolean stillLinked(Integer communityId, Long guildId, Long discordRoleId) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM community_team_role_discord_roles
                WHERE community_id=? AND guild_id=? AND discord_role_id=?
                """, Integer.class, communityId, guildId, discordRoleId);
        return count != null && count > 0;
    }

    List<Integer> assigneesOf(Integer communityId, Integer roleId) {
        return jdbc.queryForList(
            "SELECT user_id FROM community_team_role_assignments WHERE community_id=? AND role_id=? ORDER BY user_id",
            Integer.class, communityId, roleId);
    }

    /** Users to sweep: every assignee of a linked role plus every owner of a desired row. */
    @Transactional(readOnly = true)
    public List<Integer> sweepUsers(Integer communityId) {
        return jdbc.queryForList("""
                SELECT a.user_id FROM community_team_role_assignments a
                WHERE a.community_id=? AND EXISTS (
                    SELECT 1 FROM community_team_role_discord_roles l
                    WHERE l.community_id=a.community_id AND l.role_id=a.role_id)
                UNION
                SELECT s.user_id FROM community_team_discord_role_sync s
                WHERE s.community_id=? AND s.desired=1 AND s.user_id IS NOT NULL
                UNION
                SELECT ud.user_id FROM community_team_discord_role_sync s
                JOIN user_discord ud ON ud.discord_user_id=s.discord_user_id
                WHERE s.community_id=? AND s.desired=1
                """, Integer.class, communityId, communityId, communityId);
    }

    @Transactional(readOnly = true)
    public List<Integer> communitiesWithLinks() {
        return jdbc.queryForList("""
                SELECT community_id FROM community_team_role_discord_roles
                UNION
                SELECT community_id FROM community_team_discord_role_sync WHERE desired=1
                """, Integer.class);
    }

    /** Accounts whose owner disappeared (merged/deleted user): nobody requires the role any more. */
    @Transactional
    public int deactivateOrphans(Integer communityId) {
        return jdbc.update("""
                UPDATE community_team_discord_role_sync s
                LEFT JOIN user_discord ud ON ud.discord_user_id=s.discord_user_id
                SET s.desired=0,s.sync_status='PENDING',s.last_error_code=NULL,s.version=s.version+1
                WHERE s.community_id=? AND s.desired=1 AND s.user_id IS NULL AND ud.id IS NULL
                """, communityId);
    }

    // ---------------------------------------------------------------- helpers

    private CommunityTeamRole requireRole(Community community, Integer roleId) {
        return roleRepository.findByIdAndCommunity(roleId, community)
            .orElseThrow(() -> notFound("Cargo não encontrado nesta comunidade"));
    }

    /** Serialises link changes of one internal role (count limit and recomputation). */
    private void lockRoleLinks(Integer communityId, Integer roleId) {
        jdbc.query("SELECT id FROM community_team_roles WHERE community_id=? AND id=? FOR UPDATE",
            rs -> { }, communityId, roleId);
    }

    /**
     * The role must be assignable by Coddy and strictly below the actor's top role on Discord
     * (Discord's own rule; the guild owner is not limited). Returns whether it is sensitive;
     * unknown sensitivity counts as sensitive (fail closed).
     */
    private static boolean requireLinkableRole(AuthorizedGuild guild, String discordRoleId) {
        var resources = guild.resources();
        if (resources.botCapabilities() == null || !resources.botCapabilities().canManageRoles()) {
            throw conflict("Coddy não pode gerenciar cargos neste servidor");
        }
        var role = resources.roles() == null ? null : resources.roles().stream()
            .filter(r -> Objects.equals(r.id(), discordRoleId)).findFirst().orElse(null);
        if (role == null || !role.editableByBot() || role.managed()) {
            throw invalid("Cargo do Discord desconhecido, gerenciado por integração ou acima da hierarquia do Coddy");
        }
        if (!Boolean.TRUE.equals(role.editableByActor())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                "Você só pode vincular cargos do Discord abaixo do seu cargo mais alto no servidor");
        }
        return !Boolean.FALSE.equals(role.sensitive());
    }

    private static void requireSensitiveAuthority(CommunityAuthorizationService.CommunityAccessContext actor) {
        if (!actor.owner() && !actor.communityAdmin()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                "Somente o administrador da comunidade ou o dono pode gerenciar cargos com permissões administrativas do Discord");
        }
    }

    /**
     * Assigning or removing members of a role linked to a sensitive Discord role, or
     * reactivating it, grants or revokes administrative Discord permissions: admin or owner only.
     */
    public void requireSensitiveAuthority(CommunityAuthorizationService.CommunityAccessContext actor, Integer roleId) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM community_team_role_discord_roles
                WHERE community_id=? AND role_id=? AND is_sensitive=1
                """, Integer.class, actor.community().getId(), roleId);
        if (count != null && count > 0) requireSensitiveAuthority(actor);
    }

    private RoleLinks linksOf(Integer communityId, Integer roleId) {
        List<LinkedDiscordRole> links = jdbc.query("""
                SELECT l.guild_id,l.discord_role_id,MAX(l.is_sensitive) AS is_sensitive,
                       COALESCE(SUM(s.sync_status='APPLIED'),0) AS applied,
                       COALESCE(SUM(s.sync_status IN ('PENDING','PROCESSING')),0) AS pending,
                       COALESCE(SUM(s.sync_status='FAILED'),0) AS failed
                FROM community_team_role_discord_roles l
                LEFT JOIN community_team_discord_role_sync s ON s.community_id=l.community_id
                     AND s.guild_id=l.guild_id AND s.discord_role_id=l.discord_role_id AND s.desired=1
                WHERE l.community_id=? AND l.role_id=?
                GROUP BY l.guild_id,l.discord_role_id
                ORDER BY MIN(l.created_at),l.discord_role_id
                """,
            (rs, i) -> new LinkedDiscordRole(String.valueOf(rs.getLong("guild_id")),
                String.valueOf(rs.getLong("discord_role_id")), rs.getBoolean("is_sensitive"),
                new SyncCounts(rs.getLong("applied"), rs.getLong("pending"), rs.getLong("failed"))),
            communityId, roleId);
        return new RoleLinks(roleId, links, ambiguousMembersByRole(communityId).getOrDefault(roleId, 0L));
    }

    private void audit(CommunityAuthorizationService.CommunityAccessContext actor, String action,
                       Integer roleId, String metadata) {
        CommunityAuditLog entry = new CommunityAuditLog();
        entry.setCommunity(actor.community());
        entry.setActorUser(actor.user());
        entry.setAction(action);
        entry.setTargetType("TEAM_ROLE");
        entry.setTargetId(String.valueOf(roleId));
        entry.setMetadata(metadata);
        auditRepository.save(entry);
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, message);
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    private static ResponseStatusException notFound(String message) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, message);
    }
}
