package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.RaffleDtos.*;

import java.util.List;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/user/me/guilds/{guildId}/raffles")
public class RaffleController {
    private final RaffleService service;

    public RaffleController(RaffleService service) {
        this.service = service;
    }

    @GetMapping
    public List<Raffle> list(Authentication auth, @PathVariable String guildId) {
        return service.list(auth, guildId);
    }

    @PostMapping
    public Raffle create(Authentication auth, @PathVariable String guildId, @RequestBody RaffleRequest request) {
        return service.create(auth, guildId, request);
    }

    @PostMapping("/{id}/draw")
    public Raffle drawNow(Authentication auth, @PathVariable String guildId, @PathVariable long id) {
        return service.drawNow(auth, guildId, id);
    }

    @PostMapping("/{id}/cancel")
    public Raffle cancel(Authentication auth, @PathVariable String guildId, @PathVariable long id) {
        return service.cancel(auth, guildId, id);
    }

    @PostMapping("/{id}/redraw")
    public Raffle redraw(Authentication auth, @PathVariable String guildId, @PathVariable long id,
                         @RequestBody RedrawRequest request) {
        return service.redraw(auth, guildId, id, request);
    }
}
