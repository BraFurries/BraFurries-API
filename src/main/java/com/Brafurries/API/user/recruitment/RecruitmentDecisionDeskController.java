package com.Brafurries.API.user.recruitment;

import com.Brafurries.API.user.recruitment.RecruitmentDecisionDeskRepository.QueueItem;
import com.Brafurries.API.user.recruitment.RecruitmentDecisionDeskService.*;
import java.util.List;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** No candidate/reviewer access. Decisions still go through the independent guarded API. */
@RestController
@RequestMapping("/user/me/communities/{communityId}/recruitment/processes/{processId}/decisions")
public class RecruitmentDecisionDeskController {
    private final RecruitmentDecisionDeskService service;
    public RecruitmentDecisionDeskController(RecruitmentDecisionDeskService service) {
        this.service=service;
    }

    @GetMapping("/queue")
    public List<QueueItem> queue(
        Authentication auth,@PathVariable Integer communityId,
        @PathVariable Long processId,@RequestParam(required=false) Long beforeId
    ) {
        return service.queue(auth,communityId,processId,beforeId);
    }

    @GetMapping("/applications/{applicationId}")
    public ApplicationDetail detail(
        Authentication auth,@PathVariable Integer communityId,
        @PathVariable Long processId,@PathVariable Long applicationId
    ) {
        return service.detail(auth,communityId,processId,applicationId);
    }

    @GetMapping("/applications/{applicationId}/stages/{stageId}/evidence")
    public StageEvidence evidence(
        Authentication auth,@PathVariable Integer communityId,
        @PathVariable Long processId,@PathVariable Long applicationId,
        @PathVariable Long stageId
    ) {
        return service.evidence(auth,communityId,processId,applicationId,stageId);
    }

    @PostMapping("/applications/{applicationId}/publication")
    public PublicationResult publish(
        Authentication auth,@PathVariable Integer communityId,
        @PathVariable Long processId,@PathVariable Long applicationId,
        @RequestBody(required=false) PublishRequest request
    ) {
        return service.publishResult(auth,communityId,processId,applicationId,request);
    }

    @GetMapping("/waitlist")
    public List<RecruitmentDecisionDeskRepository.WaitlistEntry> waitlist(
        Authentication auth,@PathVariable Integer communityId,@PathVariable Long processId
    ) {
        return service.waitlist(auth,communityId,processId);
    }

    @PostMapping("/applications/{applicationId}/waitlist/promote")
    public PublicationResult promote(
        Authentication auth,@PathVariable Integer communityId,
        @PathVariable Long processId,@PathVariable Long applicationId
    ) {
        return service.promote(auth,communityId,processId,applicationId);
    }

    @PostMapping("/applications/{applicationId}/waitlist/move")
    public List<RecruitmentDecisionDeskRepository.WaitlistEntry> move(
        Authentication auth,@PathVariable Integer communityId,
        @PathVariable Long processId,@PathVariable Long applicationId,
        @RequestParam String direction
    ) {
        return service.move(auth,communityId,processId,applicationId,direction);
    }

    @PostMapping("/applications/{applicationId}/archive")
    public void archive(
        Authentication auth,@PathVariable Integer communityId,
        @PathVariable Long processId,@PathVariable Long applicationId
    ) {
        service.archive(auth,communityId,processId,applicationId);
    }
}
