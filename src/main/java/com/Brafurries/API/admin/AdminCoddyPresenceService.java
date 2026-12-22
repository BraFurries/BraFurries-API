package com.Brafurries.API.admin;

import com.Brafurries.API.admin.dto.AdminCoddyPresenceDtos.Response;
import com.Brafurries.API.admin.dto.AdminCoddyPresenceDtos.Server;
import com.Brafurries.API.admin.dto.AdminCoddyPresenceDtos.Summary;
import com.Brafurries.API.admin.dto.AdminDtos.AdminPagination;
import com.Brafurries.API.entity.community.CommunityDiscord;
import com.Brafurries.API.repository.community.CommunityDiscordRepository;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Order;
import jakarta.persistence.criteria.Predicate;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Global ADMIN-only Coddy presence directory. Community remains the tenant;
 * this cross-community view must never be reused for tenant-scoped endpoints.
 */
@Service
public class AdminCoddyPresenceService {
    private static final Set<String> SORTS = Set.of("name", "members", "status", "joined", "left");

    private final CommunityDiscordRepository guilds;
    private final AdminCoddyReachService reachService;

    public AdminCoddyPresenceService(CommunityDiscordRepository guilds, AdminCoddyReachService reachService) {
        this.guilds = guilds;
        this.reachService = reachService;
    }

    @Transactional(readOnly = true)
    public Response list(int page, int pageSize, String search, String status, Integer communityId,
                         String sort, String direction) {
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Pagina ou tamanho invalido");
        }
        if (communityId != null && communityId < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Community ID invalido");
        }

        String query = search == null ? "" : search.trim();
        if (query.length() > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Busca excede 100 caracteres");
        }

        String normalizedStatus = status == null ? "" : status.trim().toLowerCase(Locale.ROOT);
        Boolean activeFilter = switch (normalizedStatus) {
            case "", "all" -> null;
            case "active" -> true;
            case "inactive" -> false;
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Status de presenca invalido");
        };

        String column = sort == null || sort.isBlank() ? "joined" : sort.trim();
        if (!SORTS.contains(column)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ordenacao invalida");
        }
        boolean ascending = switch (direction == null ? "" : direction.trim().toLowerCase(Locale.ROOT)) {
            case "", "desc" -> false;
            case "asc" -> true;
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Direcao de ordenacao invalida");
        };

        var pageResult = guilds.findAll(
            filter(query, activeFilter, communityId).and(sorted(column, ascending)),
            PageRequest.of(page - 1, pageSize)
        );

        LocalDateTime nowUtc = LocalDateTime.now(ZoneOffset.UTC);
        var totals = guilds.fetchGeneralDiscordMetrics();
        var reach = reachService.read();
        long knownServers = safe(totals.getTotalDiscordCommunities());
        long activeServers = safe(totals.getActiveDiscordCommunities());

        Summary summary = new Summary(
            knownServers,
            activeServers,
            reach.reconciledServers(),
            Math.max(knownServers - activeServers, 0),
            reach.uniqueMembers(),
            guilds.countByLastBotJoinedAtGreaterThanEqual(nowUtc.minusDays(7)),
            guilds.countByLastBotLeftAtGreaterThanEqual(nowUtc.minusDays(7)),
            guilds.countByLastBotJoinedAtGreaterThanEqual(nowUtc.minusDays(30)),
            guilds.countByLastBotLeftAtGreaterThanEqual(nowUtc.minusDays(30))
        );

        return new Response(
            summary,
            pageResult.getContent().stream().map(this::toServer).toList(),
            new AdminPagination(page, pageSize, pageResult.getTotalElements(), pageResult.getTotalPages())
        );
    }

    /**
     * Ordering by entry keeps active servers first in both directions, and ties in any other column
     * show the latest entry first. Never-registered dates stay last, and name and id keep pages stable. Spring Data drops this order from the count query by itself.
     */
    private static Specification<CommunityDiscord> sorted(String column, boolean ascending) {
        return (root, criteria, cb) -> {
            Expression<?> value = switch (column) {
                case "name" -> root.get("name");
                case "members" -> cb.coalesce(root.<Integer>get("usersQuantity"), 0);
                case "status" -> root.get("active");
                case "left" -> root.get("lastBotLeftAt");
                default -> root.get("lastBotJoinedAt");
            };
            List<Order> order = new ArrayList<>();
            if ("joined".equals(column)) order.add(cb.desc(root.get("active")));
            order.add(cb.asc(cb.<Integer>selectCase().when(cb.isNull(value), 1).otherwise(0)));
            order.add(ascending ? cb.asc(value) : cb.desc(value));
            // MariaDB already puts nulls last when descending.
            if (!"joined".equals(column)) order.add(cb.desc(root.get("lastBotJoinedAt")));
            order.add(cb.asc(root.get("name")));
            order.add(cb.asc(root.get("id")));
            criteria.orderBy(order);
            return cb.conjunction();
        };
    }

    private Specification<CommunityDiscord> filter(String search, Boolean active, Integer communityId) {
        Long exactGuildId = parseDiscordGuildId(search);
        String term = "%" + escapeLike(search.toLowerCase(Locale.ROOT)) + "%";

        return (root, criteria, cb) -> {
            var community = root.join("community", JoinType.INNER);
            List<Predicate> conditions = new ArrayList<>();
            if (active != null) {
                conditions.add(cb.equal(root.get("active"), active));
            }
            if (communityId != null) {
                conditions.add(cb.equal(community.get("id"), communityId));
            }
            if (!search.isEmpty()) {
                List<Predicate> matching = new ArrayList<>();
                matching.add(cb.like(cb.lower(root.get("name")), term, '\\'));
                matching.add(cb.like(cb.lower(community.get("name")), term, '\\'));
                if (exactGuildId != null) {
                    matching.add(cb.equal(root.get("guildId"), exactGuildId));
                }
                conditions.add(cb.or(matching.toArray(Predicate[]::new)));
            }
            return cb.and(conditions.toArray(Predicate[]::new));
        };
    }

    private Long parseDiscordGuildId(String search) {
        if (!search.matches("[0-9]{1,20}")) {
            return null;
        }
        try {
            return Long.parseLong(search);
        } catch (NumberFormatException ignored) {
            // An out-of-range Discord ID is not truncated or rounded.
            return null;
        }
    }

    private String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private Server toServer(CommunityDiscord guild) {
        return new Server(
            guild.getCommunity().getId(),
            guild.getCommunity().getName(),
            String.valueOf(guild.getGuildId()),
            guild.getName(),
            Boolean.TRUE.equals(guild.getActive()),
            guild.getUsersQuantity() == null ? 0 : Math.max(guild.getUsersQuantity(), 0),
            guild.getMembershipSyncState(),
            utc(guild.getLastBotJoinedAt()),
            utc(guild.getLastBotLeftAt()),
            guild.getLastFullReconciliationAt(),
            guild.getLastMembershipEventAt()
        );
    }

    private Instant utc(LocalDateTime value) {
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    private long safe(Number number) {
        return number == null ? 0L : number.longValue();
    }
}
