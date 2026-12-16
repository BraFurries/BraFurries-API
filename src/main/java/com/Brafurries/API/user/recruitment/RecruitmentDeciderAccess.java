package com.Brafurries.API.user.recruitment;

import com.Brafurries.API.user.CommunityAuthorizationService;
import com.Brafurries.API.user.CommunityCapability;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

/**
 * Narrow read access for a designated decider who does not manage processes:
 * only an application currently awaiting a stage designated to them.
 */
@Component
public class RecruitmentDeciderAccess {
    private final CommunityAuthorizationService authorization;
    private final RecruitmentStageDeciderRepository deciders;
    private final boolean enabled;

    public RecruitmentDeciderAccess(
        CommunityAuthorizationService authorization,RecruitmentStageDeciderRepository deciders,
        @Value("${app.recruitment.final-deciders.enabled:false}") boolean enabled
    ) {
        this.authorization=authorization;this.deciders=deciders;this.enabled=enabled;
    }

    public record Access(
        CommunityAuthorizationService.CommunityAccessContext actor,Set<Long> stageIds
    ) {}

    /** Empty means the caller must apply the ordinary manager rule. */
    public Optional<Access> restricted(
        Authentication auth,Integer communityId,Long applicationId
    ) {
        if (!enabled || applicationId==null) return Optional.empty();
        var actor=authorization.resolve(auth,communityId);
        if (!actor.activeMember()
            || actor.capabilities().contains(CommunityCapability.RECRUITMENT_MANAGE_PROCESSES)
            || !actor.capabilities().contains(CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS))
            return Optional.empty();
        var stages=deciders.pendingStages(communityId,applicationId,actor.user().getId());
        return stages.isEmpty() ? Optional.empty() : Optional.of(new Access(actor,stages));
    }
}
