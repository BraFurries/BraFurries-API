package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.EconomyDtos.*;

import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/user/me/economy/roles")
public class MemberStoreRolesController {
    private final MemberStoreRolesService service;

    public MemberStoreRolesController(MemberStoreRolesService service) {
        this.service = service;
    }

    @GetMapping
    public OwnedRolesResponse list(Authentication auth) {
        return service.list(auth);
    }

    @PutMapping("/{ownedRoleId}")
    public OwnedRole setEquipped(Authentication auth, @PathVariable long ownedRoleId,
                                 @RequestBody @Valid EquipRoleRequest request) {
        return service.setEquipped(auth, ownedRoleId, request.equipped());
    }
}
