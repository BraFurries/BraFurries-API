package com.Brafurries.API.user.recruitment;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/user/me/communities/{communityId}/recruitment/reviews")
public class RecruitmentPendingReviewController {
    private final RecruitmentPendingReviewService service;

    public RecruitmentPendingReviewController(RecruitmentPendingReviewService service) {
        this.service=service;
    }

    @GetMapping("/pending")
    public RecruitmentPendingReviewService.Page pending(
        Authentication auth,@PathVariable Integer communityId,
        @RequestParam(required=false) Long beforeId
    ) {
        return service.pending(auth,communityId,beforeId);
    }
}
