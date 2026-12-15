package com.Brafurries.API.user.recruitment;

import static com.Brafurries.API.user.recruitment.RecruitmentPublicationDtos.*;

import com.Brafurries.API.entity.user.UserCommunityStatus;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** Tenant-scoped eligibility facts. No Discord roles, capabilities or owner bypass. */
@Service
public class RecruitmentEligibilityService {
    private final JdbcTemplate jdbc;

    public RecruitmentEligibilityService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public EligibilityOptions options(Integer tenant) {
        var roles = jdbc.query("SELECT id,name,active FROM community_team_roles WHERE community_id=? ORDER BY name,id",
            (rs,row) -> new EligibilityRoleOption(rs.getInt(1),rs.getString(2),rs.getBoolean(3)), tenant);
        var networks = jdbc.query("SELECT id,name, membership_sync_state='HEALTHY' AND last_full_reconciliation_at IS NOT NULL "
                + "FROM community_discord WHERE community_id=? AND active=1 ORDER BY id",
            (rs,row) -> new EligibilityNetworkOption("DISCORD",rs.getInt(1),rs.getString(2),rs.getBoolean(3)),tenant);
        return new EligibilityOptions(roles,networks);
    }

    public void validate(Integer tenant, EligibilityRules rules) {
        validate(tenant, rules, false);
    }

    public void validateConfiguration(Integer tenant, EligibilityRules rules) {
        validate(tenant, rules, true);
    }

    private void validate(Integer tenant, EligibilityRules rules, boolean requireHealthyNetwork) {
        if (rules == null || rules.minMembershipDays()<0 || rules.minMembershipDays()>3650
            || rules.punishmentFreeMonths()<0 || rules.punishmentFreeMonths()>120
            || !List.of("ANY","ALL").contains(rules.requiredRoleMode())) throw invalid("Requisitos inválidos");
        var required = new HashSet<>(rules.requiredRoleIds());
        var excluded = new HashSet<>(rules.excludedRoleIds());
        if (required.size()!=rules.requiredRoleIds().size() || excluded.size()!=rules.excludedRoleIds().size()
            || required.size()>100 || excluded.size()>100 || required.contains(null) || excluded.contains(null)
            || required.stream().anyMatch(excluded::contains)) throw invalid("Cargos duplicados ou incompatíveis");
        var networks = rules.networkRequirements();
        if (networks.size()>10 || networks.stream().anyMatch(n -> n==null || !"DISCORD".equals(n.networkType())
            || n.networkId()==null || n.minDays()<0 || n.minDays()>3650)
            || networks.stream().map(NetworkRequirement::networkId).distinct().count()!=networks.size())
            throw invalid("Requisitos de rede inválidos");
        if (required.isEmpty() && excluded.isEmpty() && networks.isEmpty()) return;
        var catalog = options(tenant);
        var activeRoles = catalog.roles().stream().filter(EligibilityRoleOption::active).map(EligibilityRoleOption::id).toList();
        if (!activeRoles.containsAll(required) || !activeRoles.containsAll(excluded))
            throw invalid("Cargo interno inexistente ou inativo nesta comunidade");
        for (var n : networks) {
            if (catalog.networks().stream().noneMatch(item -> item.id().equals(n.networkId()) && (!requireHealthyNetwork || item.verifiable())))
                throw invalid("Rede indisponível nesta comunidade");
        }
    }

    public List<String> blockers(Integer tenant, Integer userId, UserCommunityStatus membership, EligibilityRules rules) {
        var reasons = new ArrayList<String>();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        LocalDate today = now.toLocalDate();
        if (rules.minMembershipDays()>0) {
            var joined = membership.getLastJoinDate()==null ? membership.getMemberSince() : membership.getLastJoinDate();
            if (joined==null || joined.isAfter(now.minusDays(rules.minMembershipDays())))
                reasons.add("Tempo mínimo na comunidade não atendido");
        }
        if (!rules.requiredRoleIds().isEmpty() || !rules.excludedRoleIds().isEmpty()) {
            var held = jdbc.queryForList("SELECT a.role_id FROM community_team_role_assignments a "
                + "JOIN community_team_roles r ON r.community_id=a.community_id AND r.id=a.role_id "
                + "WHERE a.community_id=? AND a.user_id=? AND r.active=1",Integer.class,tenant,userId);
            boolean required = rules.requiredRoleIds().isEmpty() || ("ALL".equals(rules.requiredRoleMode())
                ? held.containsAll(rules.requiredRoleIds()) : rules.requiredRoleIds().stream().anyMatch(held::contains));
            if (!required) reasons.add("Cargos internos obrigatórios não atendidos");
            if (rules.excludedRoleIds().stream().anyMatch(held::contains)) reasons.add("Possui cargo interno impeditivo");
        }
        if (rules.noActivePunishments() && (count("SELECT COUNT(*) FROM user_warnings WHERE community_id=? AND user_id=? AND expired=0",tenant,userId)>0
            || count("SELECT COUNT(*) FROM user_bans WHERE community_id=? AND user_id=? AND revoked_at IS NULL AND (valid_until IS NULL OR valid_until>=?)",tenant,userId,today)>0))
            reasons.add("Possui punições ativas");
        if (rules.punishmentFreeMonths()>0) {
            var cutoff = today.minusMonths(rules.punishmentFreeMonths());
            if (count("SELECT COUNT(*) FROM user_warnings WHERE community_id=? AND user_id=? AND date>=? AND date<=?",tenant,userId,cutoff,today)>0
                || count("SELECT COUNT(*) FROM user_bans WHERE community_id=? AND user_id=? AND revoked_at IS NULL AND date>=? AND date<=?",tenant,userId,cutoff,today)>0)
                reasons.add("Possui punições nos últimos "+rules.punishmentFreeMonths()+" meses");
        }
        for (var n : rules.networkRequirements()) {
            // No aggregate membership fallback: the configured guild and tenant must match.
            if (count("SELECT COUNT(*) FROM community_discord d JOIN community_network_member_status m "
                + "ON m.community_id=d.community_id AND m.network_type='DISCORD' AND m.external_network_id=d.guild_id "
                + "WHERE d.community_id=? AND m.user_id=? AND d.id=? AND d.active=1 "
                + "AND d.membership_sync_state='HEALTHY' AND d.last_full_reconciliation_at IS NOT NULL "
                + "AND m.is_present=1 AND m.current_presence_since IS NOT NULL AND m.current_presence_since<=?",
                tenant,userId,n.networkId(),now.minusDays(n.minDays()))==0)
                reasons.add("Tempo mínimo de participação no Discord não comprovado ("+n.minDays()+" dias)");
        }
        return List.copyOf(reasons);
    }

    private long count(String sql, Object... args) {
        return Objects.requireNonNull(jdbc.queryForObject(sql,Long.class,args));
    }

    private ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST,message);
    }
}
