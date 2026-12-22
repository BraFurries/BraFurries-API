package com.Brafurries.API.user;

import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** Discord side of forms. Coddy reads the form and the response from the database. */
@Component
public class CoddyFormClient extends CoddyOperationClient {
    @Autowired
    public CoddyFormClient(
        @Value("${app.bot.base-url:http://127.0.0.1:18088}") String baseUrl,
        @Value("${app.bot.status-token:}") String token,
        @Value("${app.bot.connect-timeout-ms:2000}") int connectTimeoutMs,
        @Value("${app.bot.operation-timeout-ms:30000}") int operationTimeoutMs
    ) {
        this(http(connectTimeoutMs, operationTimeoutMs), baseUrl, token);
    }

    CoddyFormClient(RestClient http, String baseUrl, String token) {
        super(http, baseUrl, token);
    }

    private record Message(String messageId) {}

    /** Updates the published message, or publishes one when there is none. */
    public long publish(long guildId, long formId, long actorDiscordId) {
        return Long.parseLong(call("form.publish", http.post()
            .uri(baseUrl + "/guilds/{guildId}/forms/{formId}/publish/{actorId}", guildId, formId, actorDiscordId),
            Message.class).messageId());
    }

    /** Safe to repeat. */
    public void refresh(long guildId, long formId) {
        form(guildId, formId, "refresh");
    }

    /** Safe to repeat: a message already gone is success. */
    public void withdraw(long guildId, long formId) {
        form(guildId, formId, "withdraw");
    }

    /** Safe to repeat. */
    public void refreshResponse(long guildId, long responseId) {
        response(guildId, responseId, "refresh");
    }

    /** Safe to repeat. */
    public void giveRole(long guildId, long responseId) {
        response(guildId, responseId, "role");
    }

    /** A DM cannot be taken back or checked: ask for it at most once. */
    public void notifyDecision(long guildId, long responseId) {
        response(guildId, responseId, "notice");
    }

    private void form(long guildId, long formId, String effect) {
        call("form." + effect, http.post()
            .uri(baseUrl + "/guilds/{guildId}/forms/{formId}/{effect}", guildId, formId, effect), Map.class);
    }

    private void response(long guildId, long responseId, String effect) {
        call("form-response." + effect, http.post()
            .uri(baseUrl + "/guilds/{guildId}/form-responses/{responseId}/{effect}", guildId, responseId, effect), Map.class);
    }
}
