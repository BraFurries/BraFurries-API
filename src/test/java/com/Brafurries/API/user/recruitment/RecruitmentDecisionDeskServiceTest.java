package com.Brafurries.API.user.recruitment;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.Brafurries.API.entity.community.Community;
import com.Brafurries.API.entity.community.CommunityAuditLog;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.Brafurries.API.user.CommunityAuthorizationService;
import com.Brafurries.API.user.CommunityCapability;
import com.Brafurries.API.user.recruitment.RecruitmentDecisionDeskRepository.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class RecruitmentDecisionDeskServiceTest {
    @Mock CommunityAuthorizationService authorization;
    @Mock RecruitmentDecisionDeskRepository repository;
    @Mock CommunityAuditLogRepository audits;
    @Mock Authentication auth;
    RecruitmentDecisionDeskService service;

    private final QueueItem candidate=new QueueItem(100L,70L,80L,99,
        "Colaboradores","IN_PROGRESS",Instant.parse("2026-10-22T10:00:00Z"));
    private final StageRecord active=new StageRecord(501L,1,"Inscrição","APPLICATION",
        "AWAITING_REVIEW",null,2,null,null,null,null,null,null);

    @BeforeEach void setup() {
        service=new RecruitmentDecisionDeskService(new RecruitmentFeatureGate(true,11),
            authorization,repository,audits,new ObjectMapper(),
            new RecruitmentDeciderAccess(authorization,null,false));
    }

    private void manager(int userId,boolean activeMember) {
        var community=new Community();community.setId(11);
        var user=new User();user.setId(userId);
        when(authorization.requireCapability(auth,11,
            CommunityCapability.RECRUITMENT_MANAGE_PROCESSES)).thenReturn(
            new CommunityAuthorizationService.CommunityAccessContext(
                community,user,false,false,activeMember,
                Set.of(CommunityCapability.RECRUITMENT_MANAGE_PROCESSES),
                List.of(),Map.of(),Set.of()));
    }

    @Test void tenantGateBlocksBeforeAuthorization() {
        assertEquals(HttpStatus.NOT_FOUND,assertThrows(ResponseStatusException.class,
            ()->service.queue(auth,12,70L,null)).getStatusCode());
        verifyNoInteractions(authorization,repository,audits);
    }

    @Test void aReviewerWithoutManagerCapabilityCannotReadEvidence() {
        when(authorization.requireCapability(auth,11,
            CommunityCapability.RECRUITMENT_MANAGE_PROCESSES))
            .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
        assertEquals(HttpStatus.FORBIDDEN,assertThrows(ResponseStatusException.class,
            ()->service.evidence(auth,11,70L,100L,501L)).getStatusCode());
        verifyNoInteractions(repository,audits);
    }

    @Test void inactiveManagerCannotReadSensitiveContent() {
        manager(77,false);
        assertEquals(HttpStatus.FORBIDDEN,assertThrows(ResponseStatusException.class,
            ()->service.detail(auth,11,70L,100L)).getStatusCode());
        verifyNoInteractions(repository,audits);
    }

    @Test void managerQueueExcludesOwnApplicantAndAuditsLookup() {
        manager(77,true);
        when(repository.queue(11,70L,77,null)).thenReturn(List.of(candidate));
        assertEquals(100L,service.queue(auth,11,70L,null).get(0).id());
        verify(repository).queue(11,70L,77,null);
        verify(audits).save(org.mockito.ArgumentMatchers.argThat(
            (CommunityAuditLog log)->"RECRUITMENT_MANAGER_QUEUE_VIEWED".equals(log.getAction())));
    }

    @Test void noOwnCandidateAccessEvenWithManagerCapability() {
        manager(99,true);
        when(repository.application(11,70L,100L)).thenReturn(candidate);
        assertEquals(HttpStatus.FORBIDDEN,assertThrows(ResponseStatusException.class,
            ()->service.detail(auth,11,70L,100L)).getStatusCode());
        verify(repository,never()).applicationAnswers(anyInt(),anyLong(),anyLong());
        verify(repository,never()).applicationQuestionDefinition(anyInt(),anyLong(),anyLong());
        verifyNoInteractions(audits);
    }

    @Test void processMismatchFailsWithoutSensitiveReads() {
        manager(77,true);
        assertEquals(HttpStatus.NOT_FOUND,assertThrows(ResponseStatusException.class,
            ()->service.evidence(auth,11,71L,100L,501L)).getStatusCode());
        verify(repository,never()).evidence(anyInt(),anyLong(),anyLong(),anyLong());
        verifyNoInteractions(audits);
    }

    @Test void managerSeesApplicationAndOnlySubmittedAnswers() {
        manager(77,true);
        when(repository.application(11,70L,100L)).thenReturn(candidate);
        when(repository.stages(11,100L,80L)).thenReturn(List.of(active));
        when(repository.applicationAnswers(11,100L,80L))
            .thenReturn("{\"why\":\"Quero ajudar\"}");
        when(repository.applicationQuestionDefinition(11,100L,80L)).thenReturn("{\"questions\":[{\"id\":\"why\",\"label\":\"Motivação\",\"type\":\"LONG_TEXT\",\"correctAnswers\":[\"SECRET\"]}]}");
        var result=service.detail(auth,11,70L,100L);
        assertEquals("Motivação",result.candidateQuestions().get(0).label());
        assertFalse(new ObjectMapper().valueToTree(result.candidateQuestions()).toString().contains("SECRET"));
        assertEquals("Quero ajudar",result.candidateAnswers().get("why").asText());
        assertEquals(2,result.stages().get(0).assessmentCount());
        assertEquals(1,result.stages().get(0).policy().minimumAssessments());
        verify(audits).save(org.mockito.ArgumentMatchers.argThat(
            (CommunityAuditLog log)->"RECRUITMENT_MANAGER_APPLICATION_VIEWED".equals(log.getAction())));
    }

    @Test void systemDecisionRetainsAttributionAndManagerReadAudit() {
        manager(77,true);
        when(repository.application(11,70L,100L)).thenReturn(candidate);
        when(repository.stages(11,100L,80L)).thenReturn(List.of(
            new StageRecord(501L,1,"Inscrição","APPLICATION","COMPLETED",null,2,
                "APPROVE",null,null,Instant.parse("2026-10-22T14:00:00Z"),
                "VOTE_MAJORITY","SYSTEM")));
        var stage=service.detail(auth,11,70L,100L).stages().get(0);
        var payload=new ObjectMapper().findAndRegisterModules().valueToTree(stage);
        assertNull(stage.decidedByUserId());
        assertEquals("SYSTEM",payload.get("decisionActorType").asText());
        assertEquals("VOTE_MAJORITY",payload.get("decisionSource").asText());
        verify(audits).save(org.mockito.ArgumentMatchers.argThat(
            (CommunityAuditLog log)->"RECRUITMENT_MANAGER_APPLICATION_VIEWED".equals(log.getAction())
                && log.getActorUser().getId()==77));
    }

    @Test void futureStageEvidenceIsNeverReadable() {
        manager(77,true);
        when(repository.application(11,70L,100L)).thenReturn(candidate);
        when(repository.stages(11,100L,80L)).thenReturn(List.of(
            new StageRecord(502L,2,"Entrevista","INTERVIEW",
                "PENDING",null,0,null,null,null,null,null,null)));
        assertEquals(HttpStatus.NOT_FOUND,assertThrows(ResponseStatusException.class,
            ()->service.evidence(auth,11,70L,100L,502L)).getStatusCode());
        verify(repository,never()).evidence(anyInt(),anyLong(),anyLong(),anyLong());
        verify(repository,never()).staffQuestionDefinition(anyInt(),anyLong(),anyLong(),anyLong());
        verifyNoInteractions(audits);
    }

    @Test void managerEvidenceContainsIndependentAssessmentsAndIsAudited() {
        manager(77,true);
        when(repository.application(11,70L,100L)).thenReturn(candidate);
        when(repository.stages(11,100L,80L)).thenReturn(List.of(active));
        when(repository.evidence(11,100L,80L,501L)).thenReturn(List.of(
            new AssessmentRow(800L,82,new BigDecimal("90.00"),
                "Boa comunicação","{\"clarity\":\"ok\"}",Instant.parse("2026-10-22T10:30:00Z"))));
        when(repository.staffQuestionDefinition(11,100L,80L,501L)).thenReturn("{\"questions\":[{\"id\":\"clarity\",\"label\":\"Clareza\",\"options\":[{\"id\":\"ok\",\"label\":\"Boa\"}],\"correctAnswers\":[\"SECRET\"]}]}");
        var result=service.evidence(auth,11,70L,100L,501L);
        assertEquals("Boa",result.staffQuestions().get(0).options().get(0).label());
        assertFalse(new ObjectMapper().valueToTree(result.staffQuestions()).toString().contains("SECRET"));
        assertEquals("Boa comunicação",result.assessments().get(0).opinion());
        assertEquals("ok",result.assessments().get(0).staffAnswers().get("clarity").asText());
        assertTrue(result.truncated());
        verify(audits).save(org.mockito.ArgumentMatchers.argThat(
            (CommunityAuditLog log)->"RECRUITMENT_MANAGER_EVIDENCE_VIEWED".equals(log.getAction())));
    }

    @Test void publishingExposesTheRecordedOutcomeAndAudits() {
        manager(77,true);
        when(repository.application(11,70L,100L)).thenReturn(candidate);
        when(repository.lockedStatus(11,70L,100L)).thenReturn("AWAITING_PUBLICATION");
        when(repository.closingOutcome(11,100L)).thenReturn("REJECT");
        when(repository.publishResult(11,100L,"REJECTED")).thenReturn(true);
        var result=service.publishResult(auth,11,70L,100L,null);
        assertEquals("REJECTED",result.status());
        verify(audits).save(argThat(a->"RECRUITMENT_RESULT_PUBLISHED".equals(a.getAction())
            && "100:REJECTED".equals(a.getTargetId())));
    }

    @Test void publishingApprovesWhenTheLastDecisionApproves() {
        manager(77,true);
        when(repository.application(11,70L,100L)).thenReturn(candidate);
        when(repository.lockedStatus(11,70L,100L)).thenReturn("AWAITING_PUBLICATION");
        when(repository.closingOutcome(11,100L)).thenReturn("APPROVE");
        when(repository.publishResult(11,100L,"APPROVED")).thenReturn(true);
        assertEquals("APPROVED",service.publishResult(auth,11,70L,100L,null).status());
    }

    @Test void aBlockedExamIsPublishedAsRejectedDespiteEarlierApprovals() {
        manager(77,true);
        when(repository.application(11,70L,100L)).thenReturn(candidate);
        when(repository.lockedStatus(11,70L,100L)).thenReturn("AWAITING_PUBLICATION");
        when(repository.undecidedBlockedExam(11,100L)).thenReturn(
            new RecruitmentDecisionDeskRepository.BlockedExam(300L,false));
        when(repository.publishResult(11,100L,"REJECTED")).thenReturn(true);
        assertEquals("REJECTED",service.publishResult(auth,11,70L,100L,null).status());
        verify(repository).rejectBlockedExam(11,100L,300L,77);
        verify(repository,never()).publishResult(11,100L,"APPROVED");
    }

    @Test void aPendingExamAppealHoldsThePublication() {
        manager(77,true);
        when(repository.application(11,70L,100L)).thenReturn(candidate);
        when(repository.lockedStatus(11,70L,100L)).thenReturn("AWAITING_PUBLICATION");
        when(repository.undecidedBlockedExam(11,100L)).thenReturn(
            new RecruitmentDecisionDeskRepository.BlockedExam(300L,true));
        assertEquals(HttpStatus.CONFLICT,assertThrows(ResponseStatusException.class,
            ()->service.publishResult(auth,11,70L,100L,null)).getStatusCode());
        verify(repository,never()).rejectBlockedExam(anyInt(),anyLong(),anyLong(),anyInt());
        verify(repository,never()).publishResult(anyInt(),anyLong(),anyString());
    }

    @Test void onlyAnApplicationAwaitingPublicationCanBePublished() {
        manager(77,true);
        when(repository.application(11,70L,100L)).thenReturn(candidate);
        when(repository.lockedStatus(11,70L,100L)).thenReturn("APPROVED");
        assertEquals(HttpStatus.CONFLICT,assertThrows(ResponseStatusException.class,
            ()->service.publishResult(auth,11,70L,100L,null)).getStatusCode());
        verify(repository,never()).publishResult(anyInt(),anyLong(),anyString());
        verifyNoInteractions(audits);
    }

    @Test void publishingWithoutARecordedDecisionIsRefused() {
        manager(77,true);
        when(repository.application(11,70L,100L)).thenReturn(candidate);
        when(repository.lockedStatus(11,70L,100L)).thenReturn("AWAITING_PUBLICATION");
        when(repository.closingOutcome(11,100L)).thenReturn(null);
        assertEquals(HttpStatus.CONFLICT,assertThrows(ResponseStatusException.class,
            ()->service.publishResult(auth,11,70L,100L,null)).getStatusCode());
        verifyNoInteractions(audits);
    }

    @Test void aManagerCannotPublishTheirOwnApplication() {
        manager(99,true);
        when(repository.application(11,70L,100L)).thenReturn(candidate);
        assertEquals(HttpStatus.FORBIDDEN,assertThrows(ResponseStatusException.class,
            ()->service.publishResult(auth,11,70L,100L,null)).getStatusCode());
        verify(repository,never()).publishResult(anyInt(),anyLong(),anyString());
    }

    @Test void publishingRequiresTheManagerCapability() {
        when(authorization.requireCapability(auth,11,
            CommunityCapability.RECRUITMENT_MANAGE_PROCESSES))
            .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
        assertEquals(HttpStatus.FORBIDDEN,assertThrows(ResponseStatusException.class,
            ()->service.publishResult(auth,11,70L,100L,null)).getStatusCode());
        verifyNoInteractions(repository,audits);
    }

    @Test void anApprovedCandidateCanGoToTheEndOfTheWaitingList() {
        manager(77,true);
        when(repository.application(11,70L,100L)).thenReturn(candidate);
        when(repository.lockedStatus(11,70L,100L)).thenReturn("AWAITING_PUBLICATION");
        when(repository.closingOutcome(11,100L)).thenReturn("APPROVE");
        when(repository.nextWaitlistPosition(11,70L)).thenReturn(4);
        when(repository.publishWaitlisted(11,100L,4)).thenReturn(true);
        var result=service.publishResult(auth,11,70L,100L,
            new RecruitmentDecisionDeskService.PublishRequest("WAITLISTED"));
        assertEquals("WAITLISTED",result.status());
        verify(audits).save(argThat(a->"100:WAITLISTED".equals(a.getTargetId())));
    }

    @Test void aRejectionCannotBeTurnedIntoApprovalOrWaitlist() {
        manager(77,true);
        when(repository.application(11,70L,100L)).thenReturn(candidate);
        when(repository.lockedStatus(11,70L,100L)).thenReturn("AWAITING_PUBLICATION");
        when(repository.closingOutcome(11,100L)).thenReturn("REJECT");
        assertEquals(HttpStatus.CONFLICT,assertThrows(ResponseStatusException.class,
            ()->service.publishResult(auth,11,70L,100L,
                new RecruitmentDecisionDeskService.PublishRequest("WAITLISTED"))).getStatusCode());
        verify(repository,never()).publishWaitlisted(anyInt(),anyLong(),anyInt());
        verify(repository,never()).publishResult(anyInt(),anyLong(),anyString());
    }

    @Test void unknownPublicationOutcomeIsRejected() {
        manager(77,true);
        when(repository.application(11,70L,100L)).thenReturn(candidate);
        assertEquals(HttpStatus.BAD_REQUEST,assertThrows(ResponseStatusException.class,
            ()->service.publishResult(auth,11,70L,100L,
                new RecruitmentDecisionDeskService.PublishRequest("REJECTED"))).getStatusCode());
    }

    @Test void promotingCallsTheWaitlistedCandidateAndAudits() {
        manager(77,true);
        when(repository.application(11,70L,100L)).thenReturn(candidate);
        when(repository.promoteWaitlisted(11,70L,100L)).thenReturn(true);
        assertEquals("APPROVED",service.promote(auth,11,70L,100L).status());
        verify(audits).save(argThat(a->"RECRUITMENT_WAITLIST_PROMOTED".equals(a.getAction())));
    }

    @Test void promotingSomeoneNotWaitlistedConflicts() {
        manager(77,true);
        when(repository.application(11,70L,100L)).thenReturn(candidate);
        when(repository.promoteWaitlisted(11,70L,100L)).thenReturn(false);
        assertEquals(HttpStatus.CONFLICT,assertThrows(ResponseStatusException.class,
            ()->service.promote(auth,11,70L,100L)).getStatusCode());
        verifyNoInteractions(audits);
    }

    @Test void movingUpSwapsAndRenumbersTheQueue() {
        manager(77,true);
        when(repository.application(11,70L,101L)).thenReturn(
            new QueueItem(101L,70L,80L,98,"Colaboradores","WAITLISTED",Instant.parse("2026-10-22T10:00:00Z")));
        var first=new WaitlistEntry(100L,99,"a",1,null);
        var second=new WaitlistEntry(101L,98,"b",2,null);
        when(repository.waitlist(11,70L)).thenReturn(List.of(first,second));
        service.move(auth,11,70L,101L,"UP");
        verify(repository).setWaitlistPosition(11,101L,1);
        verify(repository).setWaitlistPosition(11,100L,2);
    }

    @Test void movingTheFirstUpChangesNothing() {
        manager(77,true);
        when(repository.application(11,70L,100L)).thenReturn(candidate);
        when(repository.waitlist(11,70L)).thenReturn(List.of(new WaitlistEntry(100L,99,"a",1,null)));
        service.move(auth,11,70L,100L,"UP");
        verify(repository,never()).setWaitlistPosition(anyInt(),anyLong(),anyInt());
        verifyNoInteractions(audits);
    }

    @Test void onlyARejectedApplicationCanBeArchived() {
        manager(77,true);
        when(repository.application(11,70L,100L)).thenReturn(candidate);
        when(repository.archiveRejected(11,70L,100L)).thenReturn(false);
        assertEquals(HttpStatus.CONFLICT,assertThrows(ResponseStatusException.class,
            ()->service.archive(auth,11,70L,100L)).getStatusCode());
        verifyNoInteractions(audits);
        when(repository.archiveRejected(11,70L,100L)).thenReturn(true);
        service.archive(auth,11,70L,100L);
        verify(audits).save(argThat(a->"RECRUITMENT_APPLICATION_ARCHIVED".equals(a.getAction())));
    }
}
