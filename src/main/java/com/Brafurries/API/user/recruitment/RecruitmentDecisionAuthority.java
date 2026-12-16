package com.Brafurries.API.user.recruitment;

import com.Brafurries.API.user.CommunityAuthorizationService;
import com.Brafurries.API.user.CommunityCapability;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * Who may take a human decision on a stage. Without designations (or with the
 * flag off) only process managers may. Once a stage designates deciders, only
 * they may: designation requires active membership and review capability.
 * Self-decision is still refused by each caller.
 */
@Component
public class RecruitmentDecisionAuthority {
    private final RecruitmentFeatureGate gate;
    private final CommunityAuthorizationService authorization;
    private final RecruitmentStageDeciderRepository deciders;
    private final boolean enabled;

    public RecruitmentDecisionAuthority(
        RecruitmentFeatureGate gate,CommunityAuthorizationService authorization,
        RecruitmentStageDeciderRepository deciders,
        @Value("${app.recruitment.final-deciders.enabled:false}") boolean enabled
    ) {
        this.gate=gate;this.authorization=authorization;
        this.deciders=deciders;this.enabled=enabled;
    }

    public boolean designatedOnly(Integer communityId,Long stageId) {
        return enabled && stageId!=null && deciders.configured(communityId,stageId);
    }

    public CommunityAuthorizationService.CommunityAccessContext require(
        Authentication auth,Integer communityId,Long stageId
    ) {
        gate.requireEnabledFor(communityId);
        boolean designatedOnly=designatedOnly(communityId,stageId);
        var actor=authorization.requireCapability(auth,communityId,designatedOnly
            ? CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS
            : CommunityCapability.RECRUITMENT_MANAGE_PROCESSES);
        if (!actor.activeMember())
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                "Decisão exige vínculo ativo com a Community");
        if (designatedOnly && !deciders.designated(communityId,stageId,actor.user().getId()))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                "Esta etapa só aceita decisão dos responsáveis designados");
        return actor;
    }
}
