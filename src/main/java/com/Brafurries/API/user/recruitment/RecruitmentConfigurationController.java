package com.Brafurries.API.user.recruitment;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import static com.Brafurries.API.user.recruitment.RecruitmentConfigurationService.*;

@RestController
@RequestMapping("/user/me/communities/{communityId}/recruitment/processes/{processId}")
public class RecruitmentConfigurationController {
    private final RecruitmentConfigurationService service;
    public RecruitmentConfigurationController(RecruitmentConfigurationService service) { this.service=service; }

    @PutMapping("/publication/draft-configuration")
    public RecruitmentPublicationDtos.PublicationCheck saveProcess(Authentication auth,
        @PathVariable Integer communityId,@PathVariable Long processId,@RequestBody ProcessConfiguration request) {
        return service.saveProcess(auth,communityId,processId,request);
    }

    @PutMapping("/stages/{stageId}/configuration")
    public RecruitmentStageEditorDtos.StageDefinitionResponse saveStage(Authentication auth,
        @PathVariable Integer communityId,@PathVariable Long processId,@PathVariable Long stageId,
        @RequestBody StageConfiguration request) {
        return service.saveStage(auth,communityId,processId,stageId,request);
    }
}
