package com.Brafurries.API.incident;

import static com.Brafurries.API.incident.CoddyIncidentDtos.*;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** Community staff: read-only incidents of their own server. */
@RestController
@RequestMapping("/user/me/guilds/{guildId}/incidents")
public class GuildCoddyIncidentController {
    private final CoddyIncidentService service;

    public GuildCoddyIncidentController(CoddyIncidentService service) {
        this.service = service;
    }

    @GetMapping
    public IncidentGroupsResponse groups(Authentication auth, @PathVariable String guildId,
                                         @RequestParam(defaultValue = "OPEN") String status) {
        return service.guildGroups(auth, guildId, status);
    }

    @GetMapping("/{fingerprint}")
    public IncidentGroupDetail group(Authentication auth, @PathVariable String guildId, @PathVariable String fingerprint) {
        return service.guildGroup(auth, guildId, fingerprint);
    }
}
