package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.GuildMessageDtos.*;
import static com.Brafurries.API.user.dto.GuildWebhookDtos.*;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/user/me/guilds/{guildId}/messages")
public class GuildMessageController {
    private final GuildMessageService service;
    private final GuildWebhookService webhooks;

    public GuildMessageController(GuildMessageService service, GuildWebhookService webhooks) {
        this.service = service;
        this.webhooks = webhooks;
    }

    @GetMapping
    public MessageAutomation overview(Authentication auth, @PathVariable String guildId) {
        return service.overview(auth, guildId);
    }

    @PostMapping("/templates")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void createTemplate(Authentication auth, @PathVariable String guildId,
                               @RequestBody MessageTemplateRequest request) {
        service.saveTemplate(auth, guildId, null, request);
    }

    @PutMapping("/templates/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateTemplate(Authentication auth, @PathVariable String guildId, @PathVariable long id,
                               @RequestBody MessageTemplateRequest request) {
        service.saveTemplate(auth, guildId, id, request);
    }

    @DeleteMapping("/templates/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteTemplate(Authentication auth, @PathVariable String guildId, @PathVariable long id) {
        service.deleteTemplate(auth, guildId, id);
    }

    @PostMapping("/schedules")
    public MessageSchedule createSchedule(Authentication auth, @PathVariable String guildId,
                                          @RequestBody MessageScheduleRequest request) {
        return service.saveSchedule(auth, guildId, null, request);
    }

    @PutMapping("/schedules/{id}")
    public MessageSchedule updateSchedule(Authentication auth, @PathVariable String guildId, @PathVariable long id,
                                          @RequestBody MessageScheduleRequest request) {
        return service.saveSchedule(auth, guildId, id, request);
    }

    @DeleteMapping("/schedules/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteSchedule(Authentication auth, @PathVariable String guildId, @PathVariable long id) {
        service.deleteSchedule(auth, guildId, id);
    }

    @PostMapping("/schedules/{id}/pause")
    public MessageSchedule pause(Authentication auth, @PathVariable String guildId, @PathVariable long id) {
        return service.pauseSchedule(auth, guildId, id);
    }

    @PostMapping("/schedules/{id}/resume")
    public MessageSchedule resume(Authentication auth, @PathVariable String guildId, @PathVariable long id) {
        return service.resumeSchedule(auth, guildId, id);
    }

    @PostMapping("/schedules/{id}/send")
    public WebhookDelivery sendNow(Authentication auth, @PathVariable String guildId, @PathVariable long id) {
        return service.sendNow(auth, guildId, id);
    }

    @GetMapping("/sent/{channelId}/{messageId}")
    public SentMessage read(Authentication auth, @PathVariable String guildId, @PathVariable String channelId,
                            @PathVariable String messageId) {
        return webhooks.readMessage(auth, guildId, channelId, messageId);
    }

    @PutMapping("/sent/{channelId}/{messageId}")
    public SentMessage edit(Authentication auth, @PathVariable String guildId, @PathVariable String channelId,
                            @PathVariable String messageId, @RequestBody WebhookMessageRequest request) {
        return webhooks.editMessage(auth, guildId, channelId, messageId, request);
    }
}
