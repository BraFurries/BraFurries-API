package com.Brafurries.API.user;

import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** Discord side of raffles. Coddy reads the raffle itself from the database. */
@Component
public class CoddyRaffleClient extends CoddyOperationClient {
    @Autowired
    public CoddyRaffleClient(
        @Value("${app.bot.base-url:http://127.0.0.1:18088}") String baseUrl,
        @Value("${app.bot.status-token:}") String token,
        @Value("${app.bot.connect-timeout-ms:2000}") int connectTimeoutMs,
        @Value("${app.bot.operation-timeout-ms:30000}") int operationTimeoutMs
    ) {
        this(http(connectTimeoutMs, operationTimeoutMs), baseUrl, token);
    }

    CoddyRaffleClient(RestClient http, String baseUrl, String token) {
        super(http, baseUrl, token);
    }

    private record Message(String messageId) {}
    private record Presence(List<String> present) {}

    /** Checks the person's and the bot's permissions in the channel before publishing. */
    public long publish(long guildId, long raffleId, long actorDiscordId) {
        return Long.parseLong(call("raffle.publish", http.post()
            .uri(baseUrl + "/guilds/{guildId}/raffles/{raffleId}/publish/{actorId}", guildId, raffleId, actorDiscordId),
            Message.class).messageId());
    }

    /** Redraws the published message from the current state; safe to repeat. */
    public void refresh(long guildId, long raffleId) {
        effect(guildId, raffleId, "refresh", Map.of(), Message.class);
    }

    public void announce(long guildId, long raffleId, List<Long> winners, boolean redraw) {
        effect(guildId, raffleId, "announce",
            Map.of("winners", winners.stream().map(String::valueOf).toList(), "redraw", redraw), Message.class);
    }

    /** Up to 50 people. An empty list only proves that Coddy is up and in the guild. */
    public List<Long> present(long guildId, long raffleId, List<Long> discordUserIds) {
        return effect(guildId, raffleId, "present",
            Map.of("users", discordUserIds.stream().map(String::valueOf).toList()), Presence.class)
            .present().stream().map(Long::valueOf).toList();
    }

    private <T> T effect(long guildId, long raffleId, String effect, Object body, Class<T> type) {
        return call("raffle." + effect, http.post()
            .uri(baseUrl + "/guilds/{guildId}/raffles/{raffleId}/{effect}", guildId, raffleId, effect)
            .body(body), type);
    }
}
