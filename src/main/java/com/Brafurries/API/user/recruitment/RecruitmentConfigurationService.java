package com.Brafurries.API.user.recruitment;

import static com.Brafurries.API.user.recruitment.RecruitmentPublicationDtos.*;
import static com.Brafurries.API.user.recruitment.RecruitmentStageEditorDtos.*;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.security.core.Authentication;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * One transaction per editor. Reuses existing authorized writes and revision checks.
 * A later failure rolls back prior writes and their audit events.
 */
@Service
public class RecruitmentConfigurationService {
    private final RecruitmentPublicationService publication;
    private final RecruitmentStageEditorService stages;
    private final RecruitmentDecisionPolicyService decisions;
    private final RecruitmentCandidateAttemptService attempts;
    private final RecruitmentObjectiveGradeService grades;

    public RecruitmentConfigurationService(RecruitmentPublicationService publication,
        RecruitmentStageEditorService stages, RecruitmentDecisionPolicyService decisions,
        RecruitmentCandidateAttemptService attempts, RecruitmentObjectiveGradeService grades) {
        this.publication=publication; this.stages=stages; this.decisions=decisions;
        this.attempts=attempts; this.grades=grades;
    }

    public record ProcessConfiguration(Long expectedRevision, EligibilityRules eligibility, String termsText) {}
    public record StageConfiguration(SaveStageRequest definition, RecruitmentDecisionPolicy decisionPolicy,
        RecruitmentCandidateAttemptService.ConfigureRequest attemptPolicy,
        RecruitmentObjectiveGradeService.ConfigureRequest gradePolicy) {}

    @Transactional
    public PublicationCheck saveProcess(Authentication auth, Integer communityId, Long processId,
        ProcessConfiguration request) {
        if (request==null || request.expectedRevision()==null || request.expectedRevision()<0 ||
            (request.eligibility()==null && request.termsText()==null)) throw invalid();
        long revision=request.expectedRevision();
        PublicationCheck result=null;
        if (request.eligibility()!=null) {
            result=publication.configureEligibility(auth,communityId,processId,
                new UpdateEligibilityRequest(revision,request.eligibility()));
            revision=result.draftRevision();
        }
        if (request.termsText()!=null) {
            result=publication.configureTerms(auth,communityId,processId,
                new UpdateTermsRequest(revision,request.termsText()));
        }
        return result;
    }

    @Transactional
    public StageDefinitionResponse saveStage(Authentication auth,Integer communityId,Long processId,Long stageId,
        StageConfiguration request) {
        if (request==null || request.definition()==null || request.definition().stageType()==null) throw invalid();
        boolean automatic=request.definition().stageType()==RecruitmentDraftDtos.StageType.AUTO_EVALUATION;
        if ((automatic && request.decisionPolicy()!=null) ||
            (!automatic && (request.attemptPolicy()!=null || request.gradePolicy()!=null))) throw invalid();
        var updated=stages.update(auth,communityId,processId,stageId,request.definition());
        long revision=updated.draftRevision();
        if (request.decisionPolicy()!=null) {
            revision=decisions.update(auth,communityId,processId,stageId,
                new RecruitmentDecisionPolicyService.SavePolicyRequest(request.decisionPolicy(),revision)).draftRevision();
        }
        var attempt=request.attemptPolicy();
        if (attempt!=null) {
            revision=attempts.configure(auth,communityId,processId,stageId,
                new RecruitmentCandidateAttemptService.ConfigureRequest(revision,attempt.maxAttempts(),
                    attempt.timeLimitSeconds(),attempt.deadlineAt(),attempt.hardDeadline(),
                    attempt.maxFocusLosses(),attempt.blockCopy())).draftRevision();
        }
        var grade=request.gradePolicy();
        if (grade!=null) {
            revision=grades.configure(auth,communityId,processId,stageId,
                new RecruitmentObjectiveGradeService.ConfigureRequest(revision,grade.passingPercentage(),
                    grade.resultStrategy(),grade.scoreVisibility(),grade.scoreReleaseAt(),
                    grade.autoApprovePercentage())).revision();
        }
        return new StageDefinitionResponse(updated.id(),updated.processId(),updated.versionId(),updated.position(),
            updated.internalName(),updated.publicName(),updated.stageType(),updated.candidateForm(),updated.staffForm(),revision);
    }

    private ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST,"Configuração do rascunho inválida");
    }
}
