package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.GuildWebhookDtos.*;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** Webhooks and their messages, executed by Coddy. */
@Component
public class CoddyWebhookClient extends CoddyOperationClient {
    @Autowired
    public CoddyWebhookClient(
        @Value("${app.bot.base-url:http://127.0.0.1:18088}") String baseUrl,
        @Value("${app.bot.status-token:}") String token,
        @Value("${app.bot.connect-timeout-ms:2000}") int connectTimeoutMs,
        @Value("${app.bot.operation-timeout-ms:30000}") int operationTimeoutMs
    ) {
        this(http(connectTimeoutMs, operationTimeoutMs), baseUrl, token);
    }

    CoddyWebhookClient(RestClient http, String baseUrl, String token) {
        super(http, baseUrl, token);
    }

    public WebhooksState list(String guildId, Long actorId) {
        return call("list", http.get()
            .uri(baseUrl + "/guilds/{guildId}/webhooks/{actorId}", guildId, actorId), WebhooksState.class);
    }

    public Webhook create(String guildId, Long actorId, CreateWebhookRequest request) {
        return call("create", http.post()
            .uri(baseUrl + "/guilds/{guildId}/webhooks/{actorId}", guildId, actorId)
            .body(request), Webhook.class);
    }

    public Webhook delete(String guildId, Long actorId, String webhookId) {
        return call("delete", http.delete()
            .uri(baseUrl + "/guilds/{guildId}/webhooks/{webhookId}/{actorId}", guildId, webhookId, actorId),
            Webhook.class);
    }

    public WebhookDelivery send(String guildId, Long actorId, String webhookId, WebhookMessageRequest request) {
        return call("send", http.post()
            .uri(baseUrl + "/guilds/{guildId}/webhooks/{webhookId}/messages/{actorId}", guildId, webhookId, actorId)
            .body(request), WebhookDelivery.class);
    }

    public SentMessage readMessage(String guildId, Long actorId, String channelId, String messageId) {
        return call("message.read", http.get()
            .uri(baseUrl + "/guilds/{guildId}/webhook-messages/{channelId}/{messageId}/{actorId}",
                guildId, channelId, messageId, actorId), SentMessage.class);
    }

    public SentMessage editMessage(String guildId, Long actorId, String channelId, String messageId,
                                   WebhookMessageRequest request) {
        return call("message.edit", http.put()
            .uri(baseUrl + "/guilds/{guildId}/webhook-messages/{channelId}/{messageId}/{actorId}",
                guildId, channelId, messageId, actorId)
            .body(request), SentMessage.class);
    }
}
