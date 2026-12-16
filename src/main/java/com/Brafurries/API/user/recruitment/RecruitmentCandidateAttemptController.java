package com.Brafurries.API.user.recruitment;

import com.Brafurries.API.user.recruitment.RecruitmentCandidateAttemptService.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** Candidate routes are own-application only and never expose the answer key. */
@RestController
@RequestMapping("/user/me/communities/{communityId}/recruitment/applications/{applicationId}/stages/{stageId}/attempts")
public class RecruitmentCandidateAttemptController {
    private final RecruitmentCandidateAttemptService service;
    private final RecruitmentObjectiveAutoProgression progression;
    public RecruitmentCandidateAttemptController(
        RecruitmentCandidateAttemptService service,RecruitmentObjectiveAutoProgression progression
    ) {
        this.service=service;this.progression=progression;
    }
    @GetMapping("/scores")
    public java.util.List<PublicScore> scores(
        Authentication auth,@PathVariable Integer communityId,
        @PathVariable Long applicationId,@PathVariable Long stageId
    ) { return service.ownScores(auth,communityId,applicationId,stageId); }

    @PostMapping("/start")
    public AttemptSession start(
        Authentication auth,@PathVariable Integer communityId,
        @PathVariable Long applicationId,@PathVariable Long stageId
    ) { return service.start(auth,communityId,applicationId,stageId); }

    @PostMapping("/{attemptId}/integrity-events")
    public IntegrityEventReceipt integrity(
        Authentication auth,@PathVariable Integer communityId,
        @PathVariable Long applicationId,@PathVariable Long stageId,
        @PathVariable Long attemptId,@RequestBody IntegrityEventRequest request
    ) { return service.recordIntegrityEvent(auth,communityId,applicationId,stageId,attemptId,request); }

    @PostMapping("/{attemptId}/focus-warning/ack")
    public FocusAcknowledgement acknowledgeFocusWarning(
        Authentication auth,@PathVariable Integer communityId,
        @PathVariable Long applicationId,@PathVariable Long stageId,
        @PathVariable Long attemptId
    ) { return service.acknowledgeFocusWarning(auth,communityId,applicationId,stageId,attemptId); }

    @GetMapping("/{attemptId}/draft")
    public org.springframework.http.ResponseEntity<DraftResponse> draft(
        Authentication auth,@PathVariable Integer communityId,
        @PathVariable Long applicationId,@PathVariable Long stageId,
        @PathVariable Long attemptId) {
        return org.springframework.http.ResponseEntity.ok()
            .cacheControl(org.springframework.http.CacheControl.noStore())
            .body(service.draft(auth,communityId,applicationId,stageId,attemptId));
    }

    @PutMapping("/{attemptId}/draft")
    public org.springframework.http.ResponseEntity<DraftResponse> saveDraft(
        Authentication auth,@PathVariable Integer communityId,
        @PathVariable Long applicationId,@PathVariable Long stageId,
        @PathVariable Long attemptId,@RequestBody DraftRequest request) {
        return org.springframework.http.ResponseEntity.ok()
            .cacheControl(org.springframework.http.CacheControl.noStore())
            .body(service.saveDraft(auth,communityId,applicationId,stageId,attemptId,request));
    }

    @PostMapping("/{attemptId}/submit")
    public Submission submit(
        Authentication auth,@PathVariable Integer communityId,
        @PathVariable Long applicationId,@PathVariable Long stageId,
        @PathVariable Long attemptId,@RequestBody SubmitRequest request
    ) {
        var receipt=service.submit(auth,communityId,applicationId,stageId,attemptId,request);
        progression.afterSubmission(communityId,applicationId,stageId);
        return receipt;
    }
}

@RestController
@RequestMapping("/user/me/communities/{communityId}/recruitment/applications/{applicationId}/exams")
class RecruitmentCandidateAvailableExamController {
    private final RecruitmentCandidateAttemptService service;
    RecruitmentCandidateAvailableExamController(RecruitmentCandidateAttemptService service) {
        this.service=service;
    }
    @GetMapping
    public java.util.List<RecruitmentCandidateAttemptService.CandidateExam> available(
        Authentication auth,@PathVariable Integer communityId,@PathVariable Long applicationId
    ) { return service.availableExams(auth,communityId,applicationId); }
}

/** Candidate-owned numeric score history, including completed exams. */
@RestController
@RequestMapping("/user/me/communities/{communityId}/recruitment/applications/{applicationId}/released-scores")
class RecruitmentCandidateReleasedScoreController {
    private final RecruitmentCandidateAttemptService service;
    RecruitmentCandidateReleasedScoreController(RecruitmentCandidateAttemptService service) {
        this.service=service;
    }

    @GetMapping
    public java.util.List<RecruitmentCandidateAttemptService.ReleasedScoreStage> scores(
        Authentication auth,@PathVariable Integer communityId,@PathVariable Long applicationId
    ) { return service.releasedScores(auth,communityId,applicationId); }
}

@RestController
@RequestMapping("/user/me/communities/{communityId}/recruitment/processes/{processId}/stages/{stageId}/attempt-policy")
class RecruitmentCandidateAttemptPolicyController {
    private final RecruitmentCandidateAttemptService service;
    RecruitmentCandidateAttemptPolicyController(RecruitmentCandidateAttemptService service) {
        this.service=service;
    }
    @GetMapping
    public PolicyResponse policy(
        Authentication auth,@PathVariable Integer communityId,
        @PathVariable Long processId,@PathVariable Long stageId
    ) { return service.policy(auth,communityId,processId,stageId); }

    @PutMapping
    public PolicyResponse configure(
        Authentication auth,@PathVariable Integer communityId,
        @PathVariable Long processId,@PathVariable Long stageId,
        @RequestBody ConfigureRequest request
    ) { return service.configure(auth,communityId,processId,stageId,request); }
}
