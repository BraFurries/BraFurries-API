package com.Brafurries.API.user;

import com.Brafurries.API.user.GuildActorService.GuildActor;
import com.Brafurries.API.user.dto.GuildWebhookDtos.WebhookMessageRequest;
import java.time.Instant;
import org.springframework.stereotype.Service;

/** For other domains to post through a webhook as the person who set it up, with the usual audit and history. */
@Service
public class GuildNoticeSender {
    private final GuildActorService actors;
    private final GuildWebhookService webhooks;
    private final CoddyWebhookClient coddy;
    private final GuildMessageStore store;

    public GuildNoticeSender(GuildActorService actors, GuildWebhookService webhooks,
                             CoddyWebhookClient coddy, GuildMessageStore store) {
        this.actors = actors;
        this.webhooks = webhooks;
        this.coddy = coddy;
        this.store = store;
    }

    /** Proves that Coddy is up and still knows this person in the server, before anything is claimed. */
    public GuildActor ready(int userId, long guildId) {
        GuildActor actor = actors.owner(userId, guildId);
        coddy.list(actor.guildId(), actor.discordUserId());
        return actor;
    }

    public void send(GuildActor actor, long webhookId, String label, WebhookMessageRequest message) {
        WebhookMessageRequest valid = GuildWebhookService.validated(message);
        webhooks.deliver(actor, String.valueOf(webhookId), valid, store.startDelivery(actor.guild(), null, null, label,
            webhookId, actor.user().getId(), "SENDING", null, Instant.now()));
    }

    public static String describe(String code) {
        return CoddyOperationClient.describe(code);
    }
}
