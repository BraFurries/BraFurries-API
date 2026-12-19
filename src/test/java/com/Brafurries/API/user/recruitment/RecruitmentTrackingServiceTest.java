package com.Brafurries.API.user.recruitment;

import static com.Brafurries.API.user.recruitment.RecruitmentTrackingDtos.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.Brafurries.API.entity.community.Community;
import com.Brafurries.API.entity.community.CommunityAuditLog;
import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.user.CommunityAuthorizationService;
import com.Brafurries.API.user.CommunityCapability;
import com.fasterxml.jackson.databind.ObjectMapper;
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
class RecruitmentTrackingServiceTest {
    @Mock CommunityAuthorizationService authorization;
    @Mock RecruitmentTrackingRepository repository;
    @Mock Authentication auth;
    @Mock CommunityAuditLogRepository audits;
    @Mock RecruitmentCandidateAttemptRepository attempts;
    @Mock RecruitmentObjectiveGradeRepository grades;

    RecruitmentTrackingService service;

    @BeforeEach void setup() {
        service = new RecruitmentTrackingService(
            new RecruitmentFeatureGate(true, 11), authorization, repository, new ObjectMapper(), audits, attempts, grades
        );
    }

    private CommunityAuthorizationService.CommunityAccessContext actor(
        int userId, boolean active, Set<CommunityCapability> capabilities
    ) {
        var community = new Community(); community.setId(11);
        var user = new User(); user.setId(userId);
        return new CommunityAuthorizationService.CommunityAccessContext(
            community, user, false, false, active, capabilities,
            List.of(), Map.of(), Set.of()
        );
    }

    @Test void featureGateBlocksWrongCommunityBeforeReadingPrivateData() {
        assertEquals(HttpStatus.NOT_FOUND,
            assertThrows(ResponseStatusException.class, () ->
                service.queue(auth, 12, 70L, null)).getStatusCode());
        verifyNoInteractions(authorization, repository);
    }

    @Test void inactiveApplicantCannotReadEvenTheirOwnStatus() {
        when(authorization.resolve(auth,11)).thenReturn(actor(99,false,Set.of()));
        assertEquals(HttpStatus.NOT_FOUND,
            assertThrows(ResponseStatusException.class, () ->
                service.own(auth,11,null)).getStatusCode());
        verifyNoInteractions(repository);
    }

    @Test void ownListAlwaysUsesAuthenticatedUserAndPublicReceipt() {
        when(authorization.resolve(auth,11)).thenReturn(actor(99,true,Set.of()));
        when(repository.own(11,99,50L)).thenReturn(List.of(
            new OwnApplication(20L,70L,"Staff",Instant.parse("2026-10-22T10:00:00Z"),"RECEIVED")
        ));
        var result = service.own(auth,11,50L);
        assertEquals(1,result.size());
        assertEquals("RECEIVED",result.get(0).publicStatus());
        verify(repository).own(11,99,50L);
        verifyNoMoreInteractions(repository);
    }

    @Test void cannotEnumerateAnotherCandidatesReceipt() {
        when(authorization.resolve(auth,11)).thenReturn(actor(99,true,Set.of()));
        assertEquals(HttpStatus.NOT_FOUND,
            assertThrows(ResponseStatusException.class, () ->
                service.ownDetail(auth,11,201L)).getStatusCode());
        verify(repository).ownById(11,99,201L);
    }

    @Test void managementOrPublicationAloneCannotAccessPrivateQueue() {
        when(authorization.requireCapability(auth,11,
            CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS))
            .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
        assertEquals(HttpStatus.FORBIDDEN,
            assertThrows(ResponseStatusException.class, () ->
                service.queue(auth,11,70L,null)).getStatusCode());
        verifyNoInteractions(repository);
    }

    @Test void reviewerOnlyCanDiscoverProcessesWithOtherApplicants() {
        when(authorization.requireCapability(auth,11,
            CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS))
            .thenReturn(actor(99,true,Set.of(CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS)));
        when(repository.reviewProcesses(11,99))
            .thenReturn(List.of(new ReviewProcess(70L,"Seleção de Staff")));
        var processes = service.reviewProcesses(auth,11);
        assertEquals(70L,processes.get(0).id());
        verify(repository).reviewProcesses(11,99);
    }

    @Test void ownerWithoutActiveMembershipCannotBrowsePrivilegedTriage() {
        when(authorization.requireCapability(auth,11,
            CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS))
            .thenReturn(actor(77,false,Set.of(CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS)));
        assertEquals(HttpStatus.NOT_FOUND,
            assertThrows(ResponseStatusException.class, () ->
                service.reviewProcesses(auth,11)).getStatusCode());
        verifyNoInteractions(repository);
    }

    @Test void reviewersGetTenantAndSelfExcludedQueue() {
        when(authorization.requireCapability(auth,11,
            CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS))
            .thenReturn(actor(99,true,Set.of(CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS)));
        when(repository.queue(11,70L,99,50L)).thenReturn(List.of());
        assertTrue(service.queue(auth,11,70L,50L).isEmpty());
        verify(repository).queue(11,70L,99,50L);
    }

    @Test void reviewerCannotOpenOwnApplicationAnswers() {
        when(authorization.requireCapability(auth,11,
            CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS))
            .thenReturn(actor(99,true,Set.of(CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS)));
        when(repository.reviewById(11,100L)).thenReturn(
            new ReviewQueueItem(100L,70L,80L,99,"Staff","IN_PROGRESS",Instant.now())
        );
        assertEquals(HttpStatus.FORBIDDEN,
            assertThrows(ResponseStatusException.class, () ->
                service.reviewDetail(auth,11,100L)).getStatusCode());
        verify(repository,never()).candidateAnswers(org.mockito.ArgumentMatchers.anyInt(),
            org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyInt());
        verify(repository,never()).reviewStages(org.mockito.ArgumentMatchers.anyInt(),
            org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyInt());
        verifyNoInteractions(audits);
    }

    @Test void historyIsRefusedForTheReviewersOwnApplication() {
        when(authorization.requireCapability(auth,11,
            CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS))
            .thenReturn(actor(99,true,Set.of(CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS)));
        when(repository.reviewById(11,100L)).thenReturn(
            new ReviewQueueItem(100L,70L,80L,99,"Staff","IN_PROGRESS",Instant.now()));
        assertEquals(HttpStatus.FORBIDDEN,
            assertThrows(ResponseStatusException.class, () -> service.history(auth,11,100L)).getStatusCode());
        verify(repository,never()).historyStages(org.mockito.ArgumentMatchers.anyInt(),
            org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyInt());
        verifyNoInteractions(audits);
    }

    @Test void historyAppliesAntiBiasRulesPerStage() {
        when(authorization.requireCapability(auth,11,
            CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS))
            .thenReturn(actor(77,true,Set.of(CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS)));
        when(repository.reviewById(11,100L)).thenReturn(
            new ReviewQueueItem(100L,70L,80L,390,"Staff","IN_PROGRESS",Instant.now()));
        when(repository.canReview(11,100L,77)).thenReturn(true);
        var form = "{\"questions\":[{\"id\":\"q1\",\"label\":\"Postura\",\"type\":\"TEXT\"}]}";
        when(repository.historyStages(11,100L,77)).thenReturn(List.of(
            new RecruitmentTrackingRepository.HistoryStageRow(1,1,"Inscrição","APPLICATION","COMPLETED",null,false),
            new RecruitmentTrackingRepository.HistoryStageRow(2,2,"Prova","AUTO_EVALUATION","COMPLETED",null,false),
            new RecruitmentTrackingRepository.HistoryStageRow(3,3,"Análise","HUMAN_EVALUATION","IN_PROGRESS",form,false),
            new RecruitmentTrackingRepository.HistoryStageRow(4,4,"Meu parecer","HUMAN_EVALUATION","COMPLETED",form,true),
            new RecruitmentTrackingRepository.HistoryStageRow(5,5,"Entrevista","INTERVIEW","COMPLETED",form,false),
            new RecruitmentTrackingRepository.HistoryStageRow(6,6,"Futura","DECISION",null,null,false)));
        when(repository.closedAssessments(11,100L,80L,5L)).thenReturn(List.of(
            new RecruitmentTrackingRepository.HistoryAssessmentRow(new java.math.BigDecimal("8.0"),"Boa conversa",
                "{\"q1\":\"Calmo\"}",Instant.parse("2026-11-01T10:00:00Z")),
            new RecruitmentTrackingRepository.HistoryAssessmentRow(null,"Ok",null,Instant.parse("2026-11-01T11:00:00Z"))));

        when(grades.policy(11,80L,2L)).thenReturn(
            new RecruitmentObjectiveGradeRepository.GradePolicy(new java.math.BigDecimal("60"),"BEST"));
        when(grades.grades(11,100L,2L)).thenReturn(List.of(
            new RecruitmentObjectiveGradeRepository.Grade(1L,5,10,5,10,new java.math.BigDecimal("60"),false,Instant.now()),
            new RecruitmentObjectiveGradeRepository.Grade(2L,8,10,8,10,new java.math.BigDecimal("60"),true,Instant.now())));

        var history = service.history(auth,11,100L);

        assertEquals(List.of(2L,3L,4L,5L),history.stream().map(HistoryStage::stageId).toList());
        assertEquals("EXAM_RESULT",history.get(0).content());
        var exam = history.get(0).examResult();
        assertEquals(8,exam.earnedPoints());
        assertEquals(10,exam.possiblePoints());
        assertTrue(exam.passed());
        assertEquals("NOT_CLOSED",history.get(1).content());
        assertEquals("WITHHELD_OWN_PENDING",history.get(2).content());
        var interview = history.get(3);
        assertEquals("ASSESSMENTS",interview.content());
        assertEquals(List.of(1,2),interview.assessments().stream().map(HistoryAssessment::number).toList());
        assertEquals("Calmo",interview.assessments().get(0).staffAnswers().path("q1").asText());
        assertEquals("Postura",interview.staffQuestions().get(0).label());
        for (int i = 0; i < 3; i++) {
            assertTrue(history.get(i).assessments().isEmpty());
            assertTrue(history.get(i).staffQuestions().isEmpty());
        }
        verify(repository,never()).closedAssessments(11,100L,80L,2L);
        assertNull(history.get(1).examResult());
        verify(repository,never()).closedAssessments(11,100L,80L,3L);
        verify(repository,never()).closedAssessments(11,100L,80L,4L);
        verify(audits).save(any(CommunityAuditLog.class));
    }

    @Test void reviewerCanReadCandidateAnswersWithoutGabaritoOrStaffForm() {
        when(authorization.requireCapability(auth,11,
            CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS))
            .thenReturn(actor(77,true,Set.of(CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS)));
        when(repository.reviewById(11,100L)).thenReturn(
            new ReviewQueueItem(100L,70L,80L,99,"Staff","IN_PROGRESS",Instant.now())
        );
        when(repository.canReview(11,100L,77)).thenReturn(true);
        when(repository.candidateAnswers(11,100L,77)).thenReturn(
            new RecruitmentTrackingRepository.SubmittedAnswers(501L,
                "{\"motivation\":\"Quero ajudar\"}",
                "{\"questions\":[{\"id\":\"motivation\",\"label\":\"Por que quer ajudar?\",\"type\":\"SHORT_TEXT\",\"correctAnswers\":[\"segredo\"],\"points\":10}]}"
            )
        );
        when(repository.stageProgress(11,100L,77)).thenReturn(List.of(
            new StageProgress(501L,1,"Inscrição","COMPLETED"),
            new StageProgress(502L,2,"Entrevista","PENDING")
        ));
        var result = service.reviewDetail(auth,11,100L);
        assertEquals("Quero ajudar",result.candidateAnswers().get("motivation").asText());
        assertEquals(501L,result.submittedStageId());
        assertEquals("Por que quer ajudar?",result.candidateQuestions().get(0).label());
        var serialized = new ObjectMapper().valueToTree(result.candidateQuestions());
        assertFalse(serialized.toString().contains("correctAnswers"));
        assertFalse(serialized.toString().contains("segredo"));
        assertFalse(serialized.toString().contains("points"));
        assertEquals("PENDING",result.stageProgress().get(1).internalStatus());
        assertTrue(result.stages().isEmpty());
        assertFalse(result.candidateAnswers().has("correctAnswers"));
        verify(audits).save(org.mockito.ArgumentMatchers.argThat(
            (CommunityAuditLog item) -> item.getAction().equals("RECRUITMENT_APPLICATION_VIEWED")
                && item.getTargetId().equals("100")
        ));
    }

    @Test void exhaustedExamIsFlaggedInsteadOfWaitingForTheCandidate() {
        when(authorization.requireCapability(auth,11,
            CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS))
            .thenReturn(actor(77,true,Set.of(CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS)));
        when(repository.reviewById(11,100L)).thenReturn(
            new ReviewQueueItem(100L,70L,80L,99,"Staff","IN_PROGRESS",Instant.now())
        );
        when(repository.canReview(11,100L,77)).thenReturn(true);
        when(repository.stageProgress(11,100L,77)).thenReturn(List.of(
            new StageProgress(503L,3,"Prova","AWAITING_CANDIDATE")
        ));
        var now=Instant.parse("2026-12-16T12:00:00Z");
        when(attempts.policy(11,80L,503L)).thenReturn(
            new RecruitmentCandidateAttemptRepository.Policy(1,600,null,false,null,false));
        when(attempts.dbNow()).thenReturn(now);
        when(attempts.attempts(11,100L,503L)).thenReturn(List.of(
            new RecruitmentCandidateAttemptRepository.Attempt(
                1L,100L,503L,1,"SUBMITTED",now.minusSeconds(60),now,now)));
        assertTrue(service.reviewDetail(auth,11,100L).stageProgress().get(0).examClosed());
        when(attempts.attempts(11,100L,503L)).thenReturn(List.of());
        assertFalse(service.reviewDetail(auth,11,100L).stageProgress().get(0).examClosed());
    }

    @Test void broadCapabilityWithoutStageAssignmentCannotOpenAnswers() {
        when(authorization.requireCapability(auth,11,
            CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS))
            .thenReturn(actor(77,true,Set.of(CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS)));
        when(repository.reviewById(11,100L)).thenReturn(
            new ReviewQueueItem(100L,70L,80L,99,"Staff","IN_PROGRESS",Instant.now())
        );
        assertEquals(HttpStatus.NOT_FOUND,
            assertThrows(ResponseStatusException.class, () ->
                service.reviewDetail(auth,11,100L)).getStatusCode());
        verify(repository).canReview(11,100L,77);
        verify(repository,never()).stageProgress(anyInt(),anyLong(),anyInt());
        verify(repository,never()).candidateAnswers(
            org.mockito.ArgumentMatchers.anyInt(),
            org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.anyInt());
        verifyNoInteractions(audits);
    }

    @Test void malformedCursorRejectedBeforeDbQuery() {
        when(authorization.resolve(auth,11)).thenReturn(actor(99,true,Set.of()));
        assertEquals(HttpStatus.BAD_REQUEST,
            assertThrows(ResponseStatusException.class, () ->
                service.own(auth,11,0L)).getStatusCode());
        verifyNoInteractions(repository);
    }

    @Test void reviewerPermissionMayBeGrantedByRoleOrDirectUser() {
        assertTrue(CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS.roleGrantAllowed());
        assertTrue(CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS.directGrantAllowed());
        assertFalse(CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS.hierarchicalTeamScope());
    }
}
