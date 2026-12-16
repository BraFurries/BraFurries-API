package com.Brafurries.API.user.recruitment;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/user/me/communities/{communityId}/recruitment/decisions")
public class RecruitmentPendingDecisionController {
    private final RecruitmentPendingDecisionService service;

    public RecruitmentPendingDecisionController(RecruitmentPendingDecisionService service) {
        this.service=service;
    }

    @GetMapping("/pending")
    public RecruitmentPendingDecisionService.Page pending(
        Authentication auth,@PathVariable Integer communityId,
        @RequestParam(required=false) Long beforeId
    ) {
        return service.pending(auth,communityId,beforeId);
    }
}
