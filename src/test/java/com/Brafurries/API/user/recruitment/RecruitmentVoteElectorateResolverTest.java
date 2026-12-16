package com.Brafurries.API.user.recruitment;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.Brafurries.API.user.CommunityAuthorizationService;
import com.Brafurries.API.user.CommunityCapability;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RecruitmentVoteElectorateResolverTest {
    private final RecruitmentHumanReviewRepository reviews=mock(RecruitmentHumanReviewRepository.class);
    private final CommunityAuthorizationService authorization=mock(CommunityAuthorizationService.class);
    private final RecruitmentVoteElectorateResolver resolver=new RecruitmentVoteElectorateResolver(reviews,authorization);

    @Test void excludesCandidateBeforeResolvingCanonicalCapabilityOnFrozenVersion() {
        when(reviews.assessmentTarget(10,20L,30L,true)).thenReturn(
            new RecruitmentHumanReviewRepository.AssessmentTarget(
                30L,20L,40L,1,"AWAITING_REVIEW","HUMAN_EVALUATION",null));
        when(reviews.assignedUserIds(10,30L,40L)).thenReturn(Set.of(1,2,3));
        when(authorization.activeUsersWithCapability(10,Set.of(2,3),
            CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS)).thenReturn(Set.of(2));

        assertEquals(Set.of(2),resolver.resolve(10,20L,30L));
        verify(authorization).activeUsersWithCapability(10,Set.of(2,3),
            CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS);
        verifyNoMoreInteractions(authorization);
    }

    @Test void missingOrOtherTenantStageNeverResolvesUsers() {
        assertThrows(IllegalStateException.class,()->resolver.resolve(11,20L,30L));
        verifyNoInteractions(authorization);
        verify(reviews).assessmentTarget(11,20L,30L,true);
        verifyNoMoreInteractions(reviews);
    }

    @Test void automaticOrClosedStageCannotResolveElectorate() {
        when(reviews.assessmentTarget(10,20L,30L,true)).thenReturn(
            new RecruitmentHumanReviewRepository.AssessmentTarget(
                30L,20L,40L,1,"AWAITING_REVIEW","AUTO_EVALUATION",null),
            new RecruitmentHumanReviewRepository.AssessmentTarget(
                30L,20L,40L,1,"APPROVED","HUMAN_EVALUATION",null));
        assertThrows(IllegalStateException.class,()->resolver.resolve(10,20L,30L));
        assertThrows(IllegalStateException.class,()->resolver.resolve(10,20L,30L));
        verifyNoInteractions(authorization);
        verify(reviews,times(2)).assessmentTarget(10,20L,30L,true);
        verifyNoMoreInteractions(reviews);
    }
}
