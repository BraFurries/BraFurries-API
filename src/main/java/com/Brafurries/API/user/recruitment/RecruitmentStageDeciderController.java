package com.Brafurries.API.user.recruitment;

import static com.Brafurries.API.user.recruitment.RecruitmentStageDeciderService.DeciderRequest;

import com.Brafurries.API.user.recruitment.RecruitmentStageDeciderRepository.Decider;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/user/me/communities/{communityId}/recruitment/stages/{stageId}/deciders")
public class RecruitmentStageDeciderController {
    private final RecruitmentStageDeciderService deciders;

    public RecruitmentStageDeciderController(RecruitmentStageDeciderService deciders) {
        this.deciders=deciders;
    }

    @GetMapping
    public List<Decider> list(
        Authentication auth,@PathVariable Integer communityId,@PathVariable Long stageId
    ) {
        return deciders.list(auth,communityId,stageId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Decider assign(
        Authentication auth,@PathVariable Integer communityId,@PathVariable Long stageId,
        @RequestBody DeciderRequest request
    ) {
        return deciders.assign(auth,communityId,stageId,request);
    }

    @DeleteMapping("/{deciderId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(
        Authentication auth,@PathVariable Integer communityId,@PathVariable Long stageId,
        @PathVariable Long deciderId
    ) {
        deciders.revoke(auth,communityId,stageId,deciderId);
    }
}
