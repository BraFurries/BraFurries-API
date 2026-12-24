package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.RolePanelDtos.*;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/user/me/guilds/{guildId}/role-panels")
public class RolePanelController {
    private final RolePanelService service;

    public RolePanelController(RolePanelService service) {
        this.service = service;
    }

    @GetMapping
    public RolePanels list(Authentication auth, @PathVariable String guildId) {
        return service.list(auth, guildId);
    }

    @PostMapping
    public RolePanel create(Authentication auth, @PathVariable String guildId, @RequestBody RolePanelRequest request) {
        return service.create(auth, guildId, request);
    }

    @PutMapping("/{panelId}")
    public RolePanel update(Authentication auth, @PathVariable String guildId, @PathVariable long panelId,
                            @RequestBody RolePanelRequest request) {
        return service.update(auth, guildId, panelId, request);
    }

    @PostMapping("/{panelId}/republish")
    public RolePanel republish(Authentication auth, @PathVariable String guildId, @PathVariable long panelId) {
        return service.republish(auth, guildId, panelId);
    }

    @DeleteMapping("/{panelId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(Authentication auth, @PathVariable String guildId, @PathVariable long panelId) {
        service.remove(auth, guildId, panelId);
    }
}
