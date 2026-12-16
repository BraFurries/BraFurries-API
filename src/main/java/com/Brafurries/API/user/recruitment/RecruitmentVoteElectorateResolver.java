package com.Brafurries.API.user.recruitment;

import com.Brafurries.API.user.CommunityAuthorizationService;
import com.Brafurries.API.user.CommunityCapability;
import java.util.HashSet;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Internal roster resolution; never authenticates or authorizes the actual caller.
 * Snapshot creation must use a locked application-stage target and persist the
 * resolved roster in the same transaction. No runtime path is enabled here.
 */
@Service
public class RecruitmentVoteElectorateResolver {
    private final RecruitmentHumanReviewRepository reviews;
    private final CommunityAuthorizationService authorization;

    public RecruitmentVoteElectorateResolver(RecruitmentHumanReviewRepository reviews,
        CommunityAuthorizationService authorization) {
        this.reviews=reviews;
        this.authorization=authorization;
    }

    @Transactional(propagation=Propagation.MANDATORY, readOnly=true)
    public Set<Integer> resolve(Integer communityId, long applicationId, long stageId) {
        var target=reviews.assessmentTarget(communityId,applicationId,stageId,true);
        if (target==null || !"AWAITING_REVIEW".equals(target.stageStatus()) ||
            "AUTO_EVALUATION".equals(target.stageType()))
            throw new IllegalStateException("Etapa indisponível para eleitorado");
        var assigned=new HashSet<>(reviews.assignedUserIds(
            communityId,stageId,target.processVersionId()));
        assigned.remove(target.candidateUserId());
        return authorization.activeUsersWithCapability(
            communityId,Set.copyOf(assigned),CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS);
    }
}
