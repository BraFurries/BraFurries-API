package com.Brafurries.API.user.recruitment;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RecruitmentVoteLifecycleTest {
    private static final String POLICY =
        "{\"reviewMode\":\"COLLECTIVE\",\"decisionMode\":\"AUTOMATIC_VOTE\","
        + "\"minimumAssessments\":2,\"minimumVotes\":2,\"tiePolicy\":\"MANAGER_OVERRIDE\"}";

    final RecruitmentVoteElectorateResolver resolver=mock(RecruitmentVoteElectorateResolver.class);
    final RecruitmentVoteElectorateRepository electorates=mock(RecruitmentVoteElectorateRepository.class);
    final RecruitmentStageDecisionRepository decisions=mock(RecruitmentStageDecisionRepository.class);
    final RecruitmentStageVoteRepository votes=mock(RecruitmentStageVoteRepository.class);
    final CommunityAuditLogRepository audits=mock(CommunityAuditLogRepository.class);

    private RecruitmentVoteLifecycle lifecycle(boolean electorate,boolean closure) {
        return new RecruitmentVoteLifecycle(resolver,electorates,decisions,votes,audits,
            new ObjectMapper(),electorate,closure);
    }

    private void openStage(Map<Integer,String> ballots) {
        when(decisions.lockApplication(11,100L)).thenReturn(
            new RecruitmentStageDecisionRepository.Application(100,80,99,"IN_PROGRESS"));
        when(decisions.stagesLocked(11,100,80)).thenReturn(List.of(
            new RecruitmentStageDecisionRepository.Stage(501,1,"HUMAN_EVALUATION","AWAITING_REVIEW",null)));
        when(decisions.policyJson(11,501,80)).thenReturn(POLICY);
        when(electorates.loadLocked(11,100,501)).thenReturn(Optional.of(
            new RecruitmentVoteElectorateRepository.Snapshot(Set.of(1,2,3))));
        when(votes.lockedAssessors(11,100,501)).thenReturn(Set.of(1,2,3));
        when(votes.lockedBallots(11,100,501)).thenReturn(ballots);
    }

    @Test void disabledFlagsNeverTouchTheNewTables() {
        var off=lifecycle(false,false);
        off.stageOpened(11,100,501,80);
        off.excluded(11,100,501,1);
        off.hidden(11,100,501,1);
        off.closeIfDefinitive(11,100,501);
        verifyNoInteractions(resolver,electorates,decisions,votes,audits);
    }

    @Test void insufficientRosterIsNotFrozen() {
        when(decisions.policyJson(11,501,80)).thenReturn(POLICY);
        when(resolver.resolve(11,100,501)).thenReturn(Set.of(1));
        lifecycle(true,false).stageOpened(11,100,501,80);
        verify(electorates,never()).create(any(),anyLong(),anyLong(),any());
    }

    @Test void definitiveMajorityClosesWithSystemAuthorship() {
        openStage(Map.of(1,"APPROVE",2,"APPROVE"));
        when(decisions.complete(11,100,501)).thenReturn(true);
        when(decisions.setApplicationStatus(11,100,"AWAITING_PUBLICATION")).thenReturn(true);
        when(audits.insertSystemEvent(anyInt(),any(),any(),any())).thenReturn(1);
        lifecycle(true,true).closeIfDefinitive(11,100,501);
        verify(decisions).insertSystemVoteDecision(eq(11),eq(100L),eq(501L),
            eq("APPROVE"),anyString(),eq("VOTE_MAJORITY"));
    }

    @Test void openBallotKeepsTheStageWaiting() {
        openStage(Map.of(1,"APPROVE",2,"REJECT"));
        lifecycle(true,true).closeIfDefinitive(11,100,501);
        verify(decisions,never()).insertSystemVoteDecision(any(),anyLong(),anyLong(),
            any(),any(),any());
        verify(decisions,never()).complete(any(),anyLong(),anyLong());
    }
}
