package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.GuildWebhookDtos.*;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/user/me/guilds/{guildId}/webhooks")
public class GuildWebhookController {
    private final GuildWebhookService service;

    public GuildWebhookController(GuildWebhookService service) {
        this.service = service;
    }

    @GetMapping
    public WebhooksState list(Authentication auth, @PathVariable String guildId) {
        return service.list(auth, guildId);
    }

    @PostMapping
    public Webhook create(Authentication auth, @PathVariable String guildId,
                          @RequestBody CreateWebhookRequest request) {
        return service.create(auth, guildId, request);
    }

    @DeleteMapping("/{webhookId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(Authentication auth, @PathVariable String guildId, @PathVariable String webhookId) {
        service.delete(auth, guildId, webhookId);
    }

    @PostMapping("/{webhookId}/messages")
    public WebhookDelivery send(Authentication auth, @PathVariable String guildId,
                                @PathVariable String webhookId, @RequestBody WebhookMessageRequest request) {
        return service.send(auth, guildId, webhookId, request);
    }
}
