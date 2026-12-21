package com.Brafurries.API.user.recruitment;

import com.Brafurries.API.user.recruitment.RecruitmentImportDtos.ImportResult;
import com.Brafurries.API.user.recruitment.RecruitmentImportDtos.ProcessDocument;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/user/me/communities/{communityId}/recruitment/processes")
public class RecruitmentImportController {
    private final RecruitmentImportService service;

    public RecruitmentImportController(RecruitmentImportService service) {
        this.service = service;
    }

    @GetMapping("/import/template")
    public com.fasterxml.jackson.databind.JsonNode template(
        Authentication auth, @PathVariable Integer communityId
    ) {
        return service.template(auth, communityId);
    }

    @GetMapping(value = "/import/guide", produces = "text/markdown;charset=UTF-8")
    public String guide(Authentication auth, @PathVariable Integer communityId) {
        return service.guide(auth, communityId);
    }

    @PostMapping("/import")
    @ResponseStatus(HttpStatus.CREATED)
    public ImportResult importProcess(
        Authentication auth, @PathVariable Integer communityId,
        @Valid @RequestBody ProcessDocument document
    ) {
        return service.importProcess(auth, communityId, document);
    }
}
