package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.LevelDtos.*;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/user/me/guilds/{guildId}/levels")
public class LevelController {
    private final LevelService service;

    public LevelController(LevelService service) {
        this.service = service;
    }

    @GetMapping
    public LevelSetup get(Authentication auth, @PathVariable String guildId) {
        return service.get(auth, guildId);
    }

    @PutMapping("/roles")
    public LevelSetup updateRoles(Authentication auth, @PathVariable String guildId,
                                  @RequestBody LevelRolesRequest request) {
        return service.updateRoles(auth, guildId, request);
    }

    @PostMapping("/rewards")
    public LevelReward createReward(Authentication auth, @PathVariable String guildId,
                                    @RequestBody LevelRewardRequest request) {
        return service.createReward(auth, guildId, request);
    }

    @DeleteMapping("/rewards/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeReward(Authentication auth, @PathVariable String guildId, @PathVariable long id) {
        service.removeReward(auth, guildId, id);
    }
}
