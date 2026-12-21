package com.Brafurries.API.user.recruitment;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.Brafurries.API.user.recruitment.RecruitmentAutomaticDecision.Signal;
import com.Brafurries.API.user.recruitment.RecruitmentStageDecisionRepository.Application;
import com.Brafurries.API.user.recruitment.RecruitmentStageDecisionRepository.Stage;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RecruitmentAutomaticDecisionServiceTest {
    static final long APPLICATION=100L, STAGE=501L, NEXT=502L;
    static final String VERDICT_POLICY=
        "{\"reviewMode\":\"COLLECTIVE\",\"decisionMode\":\"MANUAL\",\"minimumAssessments\":3,\"automatic\":true}";
    static final String SCORE_POLICY=
        "{\"reviewMode\":\"INDIVIDUAL\",\"decisionMode\":\"MANUAL\",\"minimumAssessments\":1,"
        +"\"automatic\":true,\"scoreRejectBelow\":50,\"scoreApproveFrom\":80}";

    RecruitmentStageDecisionRepository decisions=mock(RecruitmentStageDecisionRepository.class);
    CommunityAuditLogRepository audits=mock(CommunityAuditLogRepository.class);
    RecruitmentVoteLifecycle lifecycle=mock(RecruitmentVoteLifecycle.class);
    RecruitmentAutomaticDecisionService service;

    @BeforeEach void setup() {
        service=new RecruitmentAutomaticDecisionService(decisions,audits,lifecycle,
            new ObjectMapper(),true);
        when(decisions.lockApplication(11,APPLICATION))
            .thenReturn(new Application(APPLICATION,80,99,"IN_PROGRESS"));
        when(decisions.stagesLocked(11,APPLICATION,80)).thenReturn(List.of(
            new Stage(STAGE,1,"HUMAN_EVALUATION","AWAITING_REVIEW",null),
            new Stage(NEXT,2,"HUMAN_EVALUATION","PENDING",null)));
        when(decisions.complete(11,APPLICATION,STAGE)).thenReturn(true);
        when(decisions.advance(11,APPLICATION,NEXT,"AWAITING_REVIEW")).thenReturn(true);
        when(decisions.setApplicationStatus(11,APPLICATION,"AWAITING_PUBLICATION")).thenReturn(true);
        when(audits.insertSystemEvent(anyInt(),anyString(),anyString(),anyString())).thenReturn(1);
    }

    void policy(String json) { when(decisions.policyJson(11,STAGE,80)).thenReturn(json); }
    void signals(Signal... items) {
        when(decisions.assessmentSignals(11,APPLICATION,STAGE)).thenReturn(List.of(items));
    }

    @Test void quorumDecisionAdvancesAndAuditsAsSystem() {
        policy(VERDICT_POLICY);
        signals(new Signal(null,"APPROVE"),new Signal(null,"APPROVE"));
        service.afterAssessment(11,APPLICATION,STAGE);
        verify(decisions).insertSystemReviewDecision(eq(11),eq(APPLICATION),eq(STAGE),
            eq("APPROVE"),anyString(),eq("REVIEWER_QUORUM"));
        verify(decisions).advance(11,APPLICATION,NEXT,"AWAITING_REVIEW");
        verify(audits).insertSystemEvent(11,"RECRUITMENT_STAGE_AUTO_DECIDED",
            "RECRUITMENT_APPLICATION_STAGE","100:501");
        verify(lifecycle).stageOpened(11,APPLICATION,NEXT,80);
    }

    @Test void rejectionClosesCandidacyForManualPublication() {
        policy(SCORE_POLICY);
        signals(new Signal(new BigDecimal("30"),null));
        service.afterAssessment(11,APPLICATION,STAGE);
        verify(decisions).insertSystemReviewDecision(eq(11),eq(APPLICATION),eq(STAGE),
            eq("REJECT"),anyString(),eq("SCORE_THRESHOLD"));
        verify(decisions).blockRemaining(11,APPLICATION);
        verify(decisions).setApplicationStatus(11,APPLICATION,"AWAITING_PUBLICATION");
    }

    @Test void intermediateBandAndTieChangeNothing() {
        policy(SCORE_POLICY);
        signals(new Signal(new BigDecimal("65"),null));
        service.afterAssessment(11,APPLICATION,STAGE);
        verify(decisions,never()).insertSystemReviewDecision(anyInt(),anyLong(),anyLong(),
            anyString(),anyString(),anyString());
        verify(decisions,never()).complete(anyInt(),anyLong(),anyLong());
    }

    @Test void disabledFlagDoesNothingAndDemandsNoInput() {
        var off=new RecruitmentAutomaticDecisionService(decisions,audits,lifecycle,new ObjectMapper(),false);
        off.afterAssessment(11,APPLICATION,STAGE);
        assertNull(off.missingInput(11,STAGE,80,null,null));
        verifyNoInteractions(decisions);
    }

    @Test void missingInputFollowsThePolicyShape() {
        policy(SCORE_POLICY);
        assertNotNull(service.missingInput(11,STAGE,80,null,"APPROVE"));
        assertNull(service.missingInput(11,STAGE,80,new BigDecimal("70"),null));
        policy(VERDICT_POLICY);
        assertNotNull(service.missingInput(11,STAGE,80,new BigDecimal("70"),null));
        assertNull(service.missingInput(11,STAGE,80,null,"REJECT"));
        policy("{\"reviewMode\":\"INDIVIDUAL\",\"decisionMode\":\"MANUAL\",\"minimumAssessments\":1}");
        assertNull(service.missingInput(11,STAGE,80,null,null));
    }

    @Test void staleOrOutOfOrderStagesAreIgnored() {
        policy(VERDICT_POLICY);
        signals(new Signal(null,"APPROVE"),new Signal(null,"APPROVE"));
        when(decisions.stagesLocked(11,APPLICATION,80)).thenReturn(List.of(
            new Stage(STAGE,1,"HUMAN_EVALUATION","COMPLETED",null),
            new Stage(NEXT,2,"HUMAN_EVALUATION","AWAITING_REVIEW",null)));
        service.afterAssessment(11,APPLICATION,STAGE);
        verify(decisions,never()).insertSystemReviewDecision(anyInt(),anyLong(),anyLong(),
            anyString(),anyString(),anyString());
    }

    @Test void existingDecisionIsNeverOverwritten() {
        policy(VERDICT_POLICY);
        signals(new Signal(null,"APPROVE"),new Signal(null,"APPROVE"));
        when(decisions.decision(11,APPLICATION,STAGE)).thenReturn(
            mock(RecruitmentStageDecisionRepository.Decision.class));
        service.afterAssessment(11,APPLICATION,STAGE);
        verify(decisions,never()).insertSystemReviewDecision(anyInt(),anyLong(),anyLong(),
            anyString(),anyString(),anyString());
    }
}
