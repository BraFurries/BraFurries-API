package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.GuildWebhookDtos.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

class CoddyWebhookClientTest {
    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final CoddyWebhookClient client = new CoddyWebhookClient(builder.build(), "http://coddy", "secret");
    private final WebhookMessageRequest message = new WebhookMessageRequest("Olá", null, null, false, List.of());

    @Test void sendsTheMessageWithInternalAuthentication() {
        server.expect(requestTo("http://coddy/guilds/123/webhooks/900/messages/42"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("Authorization", "Bearer secret"))
            .andExpect(jsonPath("$.content").value("Olá"))
            .andRespond(withSuccess("{\"webhookId\":\"900\",\"channelId\":\"777\",\"messageId\":\"888\"}",
                MediaType.APPLICATION_JSON));
        assertEquals("888", client.send("123", 42L, "900", message).messageId());
        server.verify();
    }

    @Test void mapsKnownCodesAndTreatsEverythingElseAsUncertain() {
        assertEquals(HttpStatus.FORBIDDEN, failure(HttpStatus.FORBIDDEN, "actor_missing_manage_webhooks"));
        assertEquals(HttpStatus.CONFLICT, failure(HttpStatus.FORBIDDEN, "bot_missing_manage_webhooks"));
        assertEquals(HttpStatus.NOT_FOUND, failure(HttpStatus.NOT_FOUND, "webhook_not_found"));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, failure(HttpStatus.UNPROCESSABLE_ENTITY, "discord_rejected"));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, failure(HttpStatus.SERVICE_UNAVAILABLE, "discord_uncertain"));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, failure(HttpStatus.NOT_FOUND, "unknown"));
    }

    @Test void refusesToCallWithoutTheInternalToken() {
        CoddyWebhookClient open = new CoddyWebhookClient(builder.build(), "http://coddy", " ");
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(ResponseStatusException.class,
            () -> open.list("123", 42L)).getStatusCode());
        server.verify();
    }

    private Object failure(HttpStatus status, String code) {
        server.reset();
        server.expect(requestTo("http://coddy/guilds/123/webhooks/900/messages/42"))
            .andRespond(withStatus(status).contentType(MediaType.APPLICATION_JSON)
                .body("{\"error\":\"" + code + "\"}"));
        return assertThrows(ResponseStatusException.class,
            () -> client.send("123", 42L, "900", message)).getStatusCode();
    }
}
