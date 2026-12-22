package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.MemberDirectoryDtos.*;

import com.Brafurries.API.admin.AdminUserCommunityContextService;
import com.Brafurries.API.entity.community.CommunityTeamRole;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.entity.user.UserCommunityStatus;
import com.Brafurries.API.entity.user.UserDiscord;
import com.Brafurries.API.repository.community.CommunityTeamRoleAssignmentRepository;
import com.Brafurries.API.repository.community.CommunityTeamRoleRepository;
import com.Brafurries.API.repository.user.UserCommunityStatusRepository;
import com.Brafurries.API.repository.user.UserDiscordRepository;
import com.Brafurries.API.repository.user.UserRepository;
import com.Brafurries.API.repository.user.UserTelegramRepository;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** Staff view of the members. Each section follows the capability that governs it. */
@Service
public class MemberDirectoryService {
    private final CommunityAuthorizationService authorization;
    private final MemberDirectoryRepository directory;
    private final UserRepository users;
    private final UserCommunityStatusRepository memberships;
    private final UserDiscordRepository discordAccounts;
    private final UserTelegramRepository telegramAccounts;
    private final CommunityTeamRoleRepository roles;
    private final CommunityTeamRoleAssignmentRepository assignments;
    private final CommunityNetworkAvailabilityService networkAvailability;
    private final CommunityMembershipStatusResolver statusResolver;
    private final AdminUserCommunityContextService communityContext;

    public MemberDirectoryService(
        CommunityAuthorizationService authorization,
        MemberDirectoryRepository directory,
        UserRepository users,
        UserCommunityStatusRepository memberships,
        UserDiscordRepository discordAccounts,
        UserTelegramRepository telegramAccounts,
        CommunityTeamRoleRepository roles,
        CommunityTeamRoleAssignmentRepository assignments,
        CommunityNetworkAvailabilityService networkAvailability,
        CommunityMembershipStatusResolver statusResolver,
        AdminUserCommunityContextService communityContext
    ) {
        this.authorization = authorization;
        this.directory = directory;
        this.users = users;
        this.memberships = memberships;
        this.discordAccounts = discordAccounts;
        this.telegramAccounts = telegramAccounts;
        this.roles = roles;
        this.assignments = assignments;
        this.networkAvailability = networkAvailability;
        this.statusResolver = statusResolver;
        this.communityContext = communityContext;
    }

    @Transactional(readOnly = true)
    public DirectoryResponse list(Authentication auth, Integer communityId, int page, int pageSize,
        String rawSearch, String rawFilter) {
        var actor = authorization.requireCapability(auth, communityId, CommunityCapability.MEMBERS_VIEW);
        boolean details = actor.capabilities().contains(CommunityCapability.MEMBER_DETAILS_VIEW);
        var filter = filter(rawFilter);
        if (filter != MemberDirectoryRepository.Filter.ALL && !details) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Permissão insuficiente para filtrar moderação");
        }
        String search = normalize(rawSearch);
        int number = Math.max(1, page);
        int size = Math.clamp(pageSize, 1, 100);
        LocalDate today = LocalDate.now();

        long total = directory.count(communityId, search, filter, today);
        List<Integer> ids = directory.userIds(communityId, search, filter, today, (number - 1L) * size, size);
        DirectorySummary summary = new DirectorySummary(
            directory.count(communityId, null, MemberDirectoryRepository.Filter.ALL, today),
            details ? directory.count(communityId, null, MemberDirectoryRepository.Filter.WARNED, today) : null,
            details ? directory.count(communityId, null, MemberDirectoryRepository.Filter.BANNED, today) : null);

        List<DirectoryMember> items = ids.isEmpty() ? List.of() : members(actor, ids, details, today);
        return new DirectoryResponse(items, summary, number, size, total, (int) ((total + size - 1) / size));
    }

    private List<DirectoryMember> members(CommunityAuthorizationService.CommunityAccessContext actor,
        List<Integer> ids, boolean details, LocalDate today) {
        Integer communityId = actor.community().getId();
        Map<Integer, User> byId = users.findAllById(ids).stream()
            .collect(Collectors.toMap(User::getId, Function.identity()));
        var statusByUser = memberships.findAllByCommunityIdAndUserIdIn(communityId, ids).stream()
            .collect(Collectors.groupingBy(status -> status.getUser().getId()));
        var discordByUser = discordAccounts.findByUserIdIn(ids).stream()
            .collect(Collectors.groupingBy(account -> account.getUser().getId()));
        var counts = details
            ? directory.counts(communityId, ids, today).stream()
                .collect(Collectors.toMap(MemberDirectoryRepository.Counts::userId, Function.identity()))
            : Map.<Integer, MemberDirectoryRepository.Counts>of();
        boolean portaria = networkAvailability.isPortariaEnabled(actor.community());

        return ids.stream().map(id -> {
            User user = byId.get(id);
            List<UserCommunityStatus> statuses = statusByUser.getOrDefault(id, List.of());
            List<UserDiscord> accounts = discordByUser.getOrDefault(id, List.of());
            UserDiscord account = accounts.size() == 1 ? accounts.getFirst() : null;
            // Display: the network identity (oldest account when several), platform fields last.
            UserDiscord shown = accounts.stream()
                .min(java.util.Comparator.comparing(UserDiscord::getId)).orElse(null);
            String local = statuses.size() == 1 ? blankToNull(statuses.getFirst().getDisplayName()) : null;
            String global = firstText(shown == null ? null : shown.getDisplayName(),
                shown == null ? null : shown.getUsername(), user.getDisplayName());
            String username = firstText(shown == null ? null : shown.getUsername(), user.getUsername());
            var count = counts.get(id);
            return new DirectoryMember(
                id,
                firstText(local, global, username, "Membro " + id),
                local,
                global,
                username,
                account == null || account.getDiscordUserId() == null ? null : String.valueOf(account.getDiscordUserId()),
                user.getProfileImageUrl(),
                statuses.size() == 1 ? statusResolver.resolve(statuses.getFirst(), portaria).apiValue() : "ambiguous",
                count == null ? null : count.activeWarnings(),
                count == null ? null : count.totalWarnings(),
                count == null ? null : count.activeBans(),
                count == null ? null : count.totalBans());
        }).toList();
    }

    @Transactional(readOnly = true)
    public MemberDossier dossier(Authentication auth, Integer communityId, Integer userId) {
        var actor = authorization.requireCapability(auth, communityId, CommunityCapability.MEMBERS_VIEW);
        var capabilities = actor.capabilities();
        var statuses = memberships.findAllByUserIdAndCommunityIdOrderByMemberSinceAscIdAsc(userId, communityId);
        if (statuses.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Membro não encontrado nesta Community");
        }
        User user = statuses.getFirst().getUser();
        boolean details = capabilities.contains(CommunityCapability.MEMBER_DETAILS_VIEW);

        List<Account> accounts = new ArrayList<>();
        List<UserDiscord> discord = discordAccounts.findAllByUserIdOrderByIdAsc(userId);
        UserDiscord shown = discord.isEmpty() ? null : discord.getFirst();
        discord.forEach(account -> accounts.add(new Account(
            "discord", account.getDiscordUserId() == null ? null : String.valueOf(account.getDiscordUserId()),
            account.getUsername(), account.getDisplayName())));
        telegramAccounts.findAllByUserIdOrderByIdAsc(userId).forEach(account -> accounts.add(new Account(
            "telegram", details ? String.valueOf(account.getTelegramUserId()) : null,
            account.getUsername(), account.getDisplayName())));

        List<String> roleNames = null;
        if (capabilities.contains(CommunityCapability.TEAM_VIEW)) {
            var assigned = assignments.findByCommunityIdAndUserIdOrderByRoleIdAsc(communityId, userId).stream()
                .map(assignment -> assignment.getRoleId()).collect(Collectors.toSet());
            roleNames = roles.findByCommunityOrderByNameAsc(actor.community()).stream()
                .filter(role -> assigned.contains(role.getId()))
                .map(CommunityTeamRole::getName).toList();
        }

        return new MemberDossier(
            userId,
            statuses.size() == 1 ? blankToNull(statuses.getFirst().getDisplayName()) : null,
            // Community screens show the Discord identity, never the platform account names.
            firstText(shown == null ? null : shown.getDisplayName(), shown == null ? null : shown.getUsername(),
                user.getDisplayName()),
            firstText(shown == null ? null : shown.getUsername(), user.getUsername()),
            List.copyOf(accounts),
            details ? directory.birthday(communityId, userId) : null,
            details ? directory.moderation(communityId, userId, LocalDate.now()) : null,
            details ? communityContext.getContext(userId, communityId) : null,
            details ? directory.events(communityId, userId) : null,
            roleNames,
            capabilities.contains(CommunityCapability.RECRUITMENT_MANAGE_PROCESSES)
                ? directory.applications(communityId, userId) : null);
    }

    private static MemberDirectoryRepository.Filter filter(String raw) {
        if (raw == null || raw.isBlank()) return MemberDirectoryRepository.Filter.ALL;
        return Stream.of(MemberDirectoryRepository.Filter.values())
            .filter(value -> value.name().equalsIgnoreCase(raw.trim()))
            .findFirst()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Filtro inválido"));
    }

    private static String normalize(String raw) {
        if (raw == null) return null;
        String search = raw.trim();
        if (search.length() > 1 && (search.startsWith("@") || search.startsWith("#"))) search = search.substring(1);
        if (search.isEmpty()) return null;
        return search.length() > 100 ? search.substring(0, 100) : search;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static String firstText(String... values) {
        return Stream.of(values).filter(value -> value != null && !value.isBlank()).findFirst().orElse(null);
    }
}
