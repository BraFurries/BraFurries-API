package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.GuildAutomationDtos.*;

import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/user/me/guilds/{guildId}/automations")
public class GuildAutomationController {
    private final GuildAutomationService service;

    public GuildAutomationController(GuildAutomationService service) { this.service = service; }

    @GetMapping("/threads")
    public ThreadAutomations threads(Authentication auth, @PathVariable String guildId) { return service.threads(auth, guildId); }

    @PutMapping("/threads")
    public ThreadAutomations updateThreads(Authentication auth, @PathVariable String guildId,
                                           @RequestBody @Valid ThreadAutomationsRequest request) {
        return service.updateThreads(auth, guildId, request);
    }

    @GetMapping("/birthday-message")
    public BirthdayMessage birthdayMessage(Authentication auth, @PathVariable String guildId) {
        return service.birthdayMessage(auth, guildId);
    }

    @PutMapping("/birthday-message")
    public BirthdayMessage updateBirthdayMessage(Authentication auth, @PathVariable String guildId,
                                                 @RequestBody @Valid BirthdayMessageRequest request) {
        return service.updateBirthdayMessage(auth, guildId, request);
    }
}
