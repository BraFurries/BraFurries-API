package com.Brafurries.API.user;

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

class CoddyRaffleClientTest {
    private static final long ID = 900000000000000001L;
    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final CoddyRaffleClient client = new CoddyRaffleClient(builder.build(), "http://coddy", "secret");

    @Test void publishesInTheNameOfThePerson() {
        server.expect(requestTo("http://coddy/guilds/123/raffles/7/publish/42")).andExpect(method(HttpMethod.POST))
            .andExpect(header("Authorization", "Bearer secret"))
            .andRespond(withSuccess("{\"messageId\":\"" + ID + "\"}", MediaType.APPLICATION_JSON));
        assertEquals(ID, client.publish(123, 7, 42));
        server.verify();
    }

    @Test void identifiersTravelAsTextSoTheyNeverLosePrecision() {
        server.expect(requestTo("http://coddy/guilds/123/raffles/7/present"))
            .andExpect(jsonPath("$.users[0]").value(String.valueOf(ID)))
            .andRespond(withSuccess("{\"present\":[\"" + ID + "\"]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://coddy/guilds/123/raffles/7/announce"))
            .andExpect(jsonPath("$.winners[0]").value(String.valueOf(ID))).andExpect(jsonPath("$.redraw").value(true))
            .andRespond(withSuccess("{\"messageId\":\"8\"}", MediaType.APPLICATION_JSON));
        assertEquals(List.of(ID), client.present(123, 7, List.of(ID)));
        client.announce(123, 7, List.of(ID), true);
        server.verify();
    }

    @Test void onlyKnownRefusalsMeanThatNothingWasPublished() {
        server.expect(requestTo("http://coddy/guilds/123/raffles/7/publish/42")).andRespond(
            withStatus(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_JSON).body("{\"error\":\"actor_cannot_send\"}"));
        server.expect(requestTo("http://coddy/guilds/123/raffles/7/publish/42")).andRespond(
            withStatus(HttpStatus.BAD_GATEWAY).body("oops"));
        assertTrue(assertThrows(GuildOperationException.class, () -> client.publish(123, 7, 42)).rejected());
        assertFalse(assertThrows(GuildOperationException.class, () -> client.publish(123, 7, 42)).rejected());
    }
}
