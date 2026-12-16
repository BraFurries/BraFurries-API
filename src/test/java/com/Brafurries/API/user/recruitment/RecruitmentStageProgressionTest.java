package com.Brafurries.API.user.recruitment;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class RecruitmentStageProgressionTest {
    private final RecruitmentStageDecisionRepository repository =
        mock(RecruitmentStageDecisionRepository.class);

    private final RecruitmentStageDecisionRepository.Stage current =
        new RecruitmentStageDecisionRepository.Stage(11L,1,"APPLICATION","AWAITING_REVIEW",null);

    @Test void approvalAdvancesOnlyTheNextStageInTheSameCommunity() {
        var next = new RecruitmentStageDecisionRepository.Stage(12L,2,"AUTO_EVALUATION","PENDING",null);
        when(repository.advance(7,99L,12L,"AWAITING_CANDIDATE")).thenReturn(true);
        assertEquals(new RecruitmentStageProgression.Transition("IN_PROGRESS",12L,"AWAITING_CANDIDATE"),
            RecruitmentStageProgression.afterDecision(repository,7,99L,List.of(current,next),0,"APPROVE"));
        verify(repository).advance(7,99L,12L,"AWAITING_CANDIDATE");
        verifyNoMoreInteractions(repository);
    }

    @Test void needsCandidateFormBeforeHumanReview() {
        var next = new RecruitmentStageDecisionRepository.Stage(12L,2,"HUMAN_EVALUATION","PENDING","{}");
        when(repository.advance(7,99L,12L,"AWAITING_CANDIDATE")).thenReturn(true);
        RecruitmentStageProgression.afterDecision(repository,7,99L,List.of(current,next),0,"APPROVE");
        verify(repository).advance(7,99L,12L,"AWAITING_CANDIDATE");
        verifyNoMoreInteractions(repository);
    }

    @Test void humanReviewDoesNotNeedCandidateWorkWhenNoFormExists() {
        var next = new RecruitmentStageDecisionRepository.Stage(12L,2,"INTERVIEW","PENDING",null);
        when(repository.advance(7,99L,12L,"AWAITING_REVIEW")).thenReturn(true);
        RecruitmentStageProgression.afterDecision(repository,7,99L,List.of(current,next),0,"APPROVE");
        verify(repository).advance(7,99L,12L,"AWAITING_REVIEW");
        verifyNoMoreInteractions(repository);
    }

    @Test void rejectionBlocksRemainingAndWaitsForPublication() {
        var next = new RecruitmentStageDecisionRepository.Stage(12L,2,"INTERVIEW","PENDING",null);
        when(repository.setApplicationStatus(7,99L,"AWAITING_PUBLICATION")).thenReturn(true);
        assertEquals(new RecruitmentStageProgression.Transition("AWAITING_PUBLICATION",null,null),
            RecruitmentStageProgression.afterDecision(repository,7,99L,List.of(current,next),0,"REJECT"));
        var order = inOrder(repository);
        order.verify(repository).blockRemaining(7,99L);
        order.verify(repository).setApplicationStatus(7,99L,"AWAITING_PUBLICATION");
        verifyNoMoreInteractions(repository);
    }

    @Test void lastApprovalWaitsForPublicationWithoutBlockingOrPublishing() {
        when(repository.setApplicationStatus(7,99L,"AWAITING_PUBLICATION")).thenReturn(true);
        assertEquals(new RecruitmentStageProgression.Transition("AWAITING_PUBLICATION",null,null),
            RecruitmentStageProgression.afterDecision(repository,7,99L,List.of(current),0,"APPROVE"));
        verify(repository).setApplicationStatus(7,99L,"AWAITING_PUBLICATION");
        verifyNoMoreInteractions(repository);
    }

    @Test void concurrentTransitionFailsClosed() {
        var next = new RecruitmentStageDecisionRepository.Stage(12L,2,"INTERVIEW","PENDING",null);
        assertThrows(ResponseStatusException.class, () ->
            RecruitmentStageProgression.afterDecision(repository,7,99L,List.of(current,next),0,"APPROVE"));
        verify(repository).advance(7,99L,12L,"AWAITING_REVIEW");
        verifyNoMoreInteractions(repository);
    }
}
