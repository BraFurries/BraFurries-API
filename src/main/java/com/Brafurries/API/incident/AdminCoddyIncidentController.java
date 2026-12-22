package com.Brafurries.API.incident;

import static com.Brafurries.API.incident.CoddyIncidentDtos.*;

import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** Platform admin: Coddy command incidents of every server. */
@RestController
@RequestMapping("/admin/coddy/incidents")
@PreAuthorize("hasRole('ADMIN')")
public class AdminCoddyIncidentController {
    private final CoddyIncidentService service;

    public AdminCoddyIncidentController(CoddyIncidentService service) {
        this.service = service;
    }

    @GetMapping
    public IncidentGroupsResponse groups(@RequestParam(defaultValue = "OPEN") String status,
                                         @RequestParam(required = false) Integer communityId) {
        return service.adminGroups(status, communityId);
    }

    @GetMapping("/{fingerprint}")
    public IncidentGroupDetail group(@PathVariable String fingerprint) {
        return service.adminGroup(fingerprint);
    }

    @PostMapping("/{fingerprint}/status")
    public ActionResult setStatus(Authentication auth, @PathVariable String fingerprint,
                                  @RequestBody @Valid StatusRequest request) {
        return service.setStatus(auth, fingerprint, request);
    }

    @PostMapping("/{fingerprint}/notify")
    public ActionResult notifyMembers(Authentication auth, @PathVariable String fingerprint,
                                      @RequestBody @Valid NotifyRequest request) {
        return service.requestNotification(auth, fingerprint, request);
    }
}
