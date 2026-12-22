package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.GuildFormDtos.*;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/user/me/guilds/{guildId}/forms")
public class GuildFormController {
    private final GuildFormService service;

    public GuildFormController(GuildFormService service) {
        this.service = service;
    }

    @GetMapping
    public List<GuildForm> list(Authentication auth, @PathVariable String guildId) {
        return service.list(auth, guildId);
    }

    @PostMapping
    public GuildForm create(Authentication auth, @PathVariable String guildId, @RequestBody FormRequest request) {
        return service.save(auth, guildId, null, request);
    }

    @PutMapping("/{id}")
    public GuildForm update(Authentication auth, @PathVariable String guildId, @PathVariable long id,
                            @RequestBody FormRequest request) {
        return service.save(auth, guildId, id, request);
    }

    @PostMapping("/{id}/publish")
    public GuildForm publish(Authentication auth, @PathVariable String guildId, @PathVariable long id) {
        return service.publish(auth, guildId, id);
    }

    @PostMapping("/{id}/close")
    public GuildForm close(Authentication auth, @PathVariable String guildId, @PathVariable long id) {
        return service.close(auth, guildId, id);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(Authentication auth, @PathVariable String guildId, @PathVariable long id) {
        service.delete(auth, guildId, id);
    }

    @GetMapping("/{id}/responses")
    public FormResponsePage responses(Authentication auth, @PathVariable String guildId, @PathVariable long id,
                                      @RequestParam(required = false) String status,
                                      @RequestParam(required = false) Long before) {
        return service.responses(auth, guildId, id, status, before);
    }

    @PostMapping("/{id}/responses/{responseId}/decision")
    public FormResponse decide(Authentication auth, @PathVariable String guildId, @PathVariable long id,
                               @PathVariable long responseId, @RequestBody DecisionRequest request) {
        return service.decide(auth, guildId, id, responseId, request);
    }

    @PostMapping("/{id}/responses/{responseId}/role")
    public FormResponse retryRole(Authentication auth, @PathVariable String guildId, @PathVariable long id,
                                  @PathVariable long responseId) {
        return service.retryRole(auth, guildId, id, responseId);
    }
}
