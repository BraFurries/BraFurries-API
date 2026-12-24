package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.AntiSpamDtos.*;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/user/me/guilds/{guildId}/anti-spam")
public class AntiSpamController {
    private final AntiSpamService service;

    public AntiSpamController(AntiSpamService service) {
        this.service = service;
    }

    @GetMapping
    public AntiSpam get(Authentication authentication, @PathVariable String guildId) {
        return service.get(authentication, guildId);
    }

    @PutMapping
    public AntiSpam update(Authentication authentication, @PathVariable String guildId,
                           @RequestBody AntiSpamSettings request) {
        return service.update(authentication, guildId, request);
    }
}
