package com.Brafurries.API.user;

import com.Brafurries.API.user.dto.TeamRoleDiscordSyncDtos.DivergenceReport;
import com.Brafurries.API.user.dto.TeamRoleDiscordSyncDtos.LinkRequest;
import com.Brafurries.API.user.dto.TeamRoleDiscordSyncDtos.MemberSyncItem;
import com.Brafurries.API.user.dto.TeamRoleDiscordSyncDtos.RoleLinks;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/user/me/communities/{communityId}/team")
public class TeamRoleDiscordSyncController {
    private final TeamRoleDiscordSyncService service;

    public TeamRoleDiscordSyncController(TeamRoleDiscordSyncService service) {
        this.service = service;
    }

    @GetMapping("/discord-links")
    public List<RoleLinks> links(Authentication auth, @PathVariable Integer communityId) {
        return service.listLinks(auth, communityId);
    }

    @PostMapping("/roles/{roleId}/discord-roles")
    public RoleLinks add(
        Authentication auth,
        @PathVariable Integer communityId,
        @PathVariable Integer roleId,
        @RequestBody @Valid LinkRequest request
    ) {
        return service.addLink(auth, communityId, roleId, request);
    }

    @DeleteMapping("/roles/{roleId}/discord-roles/{discordRoleId}")
    public RoleLinks remove(
        Authentication auth,
        @PathVariable Integer communityId,
        @PathVariable Integer roleId,
        @PathVariable String discordRoleId
    ) {
        return service.removeLink(auth, communityId, roleId, discordRoleId);
    }

    @GetMapping("/roles/{roleId}/discord-roles/{discordRoleId}/divergences")
    public DivergenceReport divergences(
        Authentication auth,
        @PathVariable Integer communityId,
        @PathVariable Integer roleId,
        @PathVariable String discordRoleId
    ) {
        return service.divergences(auth, communityId, roleId, discordRoleId);
    }

    @GetMapping("/members/{userId}/discord-sync")
    public List<MemberSyncItem> memberSync(
        Authentication auth,
        @PathVariable Integer communityId,
        @PathVariable Integer userId
    ) {
        return service.memberStatus(auth, communityId, userId);
    }
}
