package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.EconomyDtos.*;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/user/me/guilds/{guildId}/economy")
public class EconomyController {
    private final EconomyService service;

    public EconomyController(EconomyService service) {
        this.service = service;
    }

    @GetMapping
    public EconomyConfig getConfig(Authentication auth, @PathVariable String guildId) {
        return service.getConfig(auth, guildId);
    }

    @PutMapping
    public EconomyConfig updateConfig(Authentication auth, @PathVariable String guildId,
                                      @RequestBody @Valid EconomyConfigUpdateRequest request) {
        return service.updateConfig(auth, guildId, request);
    }

    @GetMapping("/store")
    public StoreItemsResponse listStore(Authentication auth, @PathVariable String guildId,
                                        @RequestParam(defaultValue = "false") boolean includeArchived) {
        return service.listStore(auth, guildId, includeArchived);
    }

    @PostMapping("/store")
    @ResponseStatus(HttpStatus.CREATED)
    public StoreItem createItem(Authentication auth, @PathVariable String guildId,
                                @RequestBody @Valid StoreItemRequest request) {
        return service.createItem(auth, guildId, request);
    }

    @PutMapping("/store/{itemId}")
    public StoreItem updateItem(Authentication auth, @PathVariable String guildId, @PathVariable int itemId,
                                @RequestBody @Valid StoreItemRequest request) {
        return service.updateItem(auth, guildId, itemId, request);
    }

    @DeleteMapping("/store/{itemId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void archiveItem(Authentication auth, @PathVariable String guildId, @PathVariable int itemId) {
        service.archiveItem(auth, guildId, itemId);
    }

    @GetMapping("/balances")
    public BalancesResponse listBalances(Authentication auth, @PathVariable String guildId,
                                         @RequestParam(required = false) String query,
                                         @RequestParam(defaultValue = "0") int page) {
        return service.listBalances(auth, guildId, query, page);
    }

    @PostMapping("/balances/{userId}")
    public BalanceAdjustmentResponse adjustBalance(Authentication auth, @PathVariable String guildId,
                                                   @PathVariable int userId,
                                                   @RequestBody @Valid BalanceAdjustmentRequest request) {
        return service.adjustBalance(auth, guildId, userId, request);
    }
}
