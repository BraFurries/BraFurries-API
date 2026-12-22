package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.GuildWebhookDtos.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.Brafurries.API.entity.community.Community;
import com.Brafurries.API.entity.community.CommunityAuditLog;
import com.Brafurries.API.entity.community.CommunityDiscord;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.Brafurries.API.repository.community.CommunityDiscordRepository;
import com.Brafurries.API.repository.user.UserDiscordRepository;
import com.Brafurries.API.repository.user.UserRepository;
import com.Brafurries.API.user.GuildManagementAccessService.AuthorizedGuild;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;

class GuildWebhookServiceTest {
    private final GuildManagementAccessService access = mock(GuildManagementAccessService.class);
    private final CoddyWebhookClient coddy = mock(CoddyWebhookClient.class);
    private final CommunityDiscordRepository links = mock(CommunityDiscordRepository.class);
    private final CommunityAuditLogRepository audits = mock(CommunityAuditLogRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final Authentication auth = new UsernamePasswordAuthenticationToken("staff@example.test", "n/a", List.of());
    private final CommunityDiscord link = new CommunityDiscord();
    private final List<String> savedActions = new ArrayList<>();
    private final GuildMessageStore store = mock(GuildMessageStore.class);
    private final UserDiscordRepository discordAccounts = mock(UserDiscordRepository.class);
    private GuildWebhookService service;

    @BeforeEach void setUp() {
        Community community = new Community();
        community.setId(5);
        link.setGuildId(123L);
        link.setCommunity(community);
        link.setActive(true);
        User user = new User();
        user.setId(7);
        when(access.authorize(auth, "123")).thenReturn(new AuthorizedGuild(42L, null));
        when(links.findByGuildId(123L)).thenReturn(Optional.of(link));
        when(users.findByEmail("staff@example.test")).thenReturn(Optional.of(user));
        when(audits.save(any())).thenAnswer(call -> {
            CommunityAuditLog row = call.getArgument(0);
            assertEquals(5, row.getCommunity().getId());
            assertEquals(7, row.getActorUser().getId());
            savedActions.add(row.getAction());
            return row;
        });
        when(store.startDelivery(eq(123L), isNull(), isNull(), isNull(), eq(900L), eq(7), eq("SENDING"), isNull(), any()))
            .thenReturn(55L);
        service = new GuildWebhookService(access,
            new GuildActorService(access, links, audits, users, discordAccounts, new ObjectMapper()), coddy, store);
    }

    private static WebhookMessageRequest message(String content, Embed... embeds) {
        return new WebhookMessageRequest(content, null, null, false, List.of(embeds));
    }

    private static Embed embed(String title, String description, String imageUrl, List<EmbedField> fields) {
        return new Embed(title, description, null, null, null, null, null, null, null, null, null, imageUrl, fields);
    }

    private void rejects(WebhookMessageRequest request) {
        ResponseStatusException error = assertThrows(ResponseStatusException.class,
            () -> service.send(auth, "123", "900", request));
        assertEquals(HttpStatus.BAD_REQUEST, error.getStatusCode());
    }

    @Test void recordsTheAttemptBeforeSendingAndSettlesItAfterwards() {
        when(coddy.send(eq("123"), eq(42L), eq("900"), any())).thenAnswer(call -> {
            assertEquals(List.of("WEBHOOK_ACTION_UNCONFIRMED"), savedActions);
            return new WebhookDelivery("900", "777", "888");
        });
        assertEquals("888", service.send(auth, "123", "900", message("Olá")).messageId());
        assertEquals(List.of("WEBHOOK_ACTION_UNCONFIRMED", "WEBHOOK_MESSAGE_SENT"), savedActions);
        verify(store).finishDelivery(eq(55L), eq("SENT"), eq(777L), eq(888L), isNull(), any());
    }

    @Test void editingKeepsIdentityAndMentionsOutOfTheRequest() {
        when(coddy.editMessage(eq("123"), eq(42L), eq("777"), eq("888"), any()))
            .thenReturn(new SentMessage("900", "777", "anuncios", "888", "Raposa", "Nova", List.of()));
        service.editMessage(auth, "123", "777", "888",
            new WebhookMessageRequest("Nova", "Outro nome", "https://example.test/a.png", true, List.of()));
        verify(coddy).editMessage("123", 42L, "777", "888",
            new WebhookMessageRequest("Nova", null, null, false, List.of()));
        assertEquals("WEBHOOK_MESSAGE_EDITED", savedActions.getLast());
    }

    @Test void auditNeverStoresTheMessageContent() {
        when(coddy.send(any(), any(), any(), any())).thenReturn(new WebhookDelivery("900", "777", "888"));
        service.send(auth, "123", "900", message("conteúdo reservado"));
        verify(audits, times(2)).save(argThat(row -> !row.getMetadata().contains("reservado")
            && row.getMetadata().contains("\"webhookId\":\"900\"")));
    }

    @Test void rejectionAndUncertainDeliveryAreAuditedDifferently() {
        when(coddy.send(any(), any(), any(), any()))
            .thenThrow(new GuildOperationException(HttpStatus.FORBIDDEN, "guild_access_denied", "x"))
            .thenThrow(new GuildOperationException(HttpStatus.SERVICE_UNAVAILABLE, "discord_uncertain", "x"));
        assertThrows(ResponseStatusException.class, () -> service.send(auth, "123", "900", message("Olá")));
        assertEquals(List.of("WEBHOOK_ACTION_UNCONFIRMED", "WEBHOOK_ACTION_REJECTED"), savedActions);
        verify(store).finishDelivery(eq(55L), eq("REJECTED"), isNull(), isNull(), eq("guild_access_denied"), any());
        savedActions.clear();
        assertThrows(ResponseStatusException.class, () -> service.send(auth, "123", "900", message("Olá")));
        assertEquals(List.of("WEBHOOK_ACTION_UNCONFIRMED"), savedActions);
        verify(store).finishDelivery(eq(55L), eq("UNCONFIRMED"), isNull(), isNull(), eq("discord_uncertain"), any());
        verify(coddy, times(2)).send(any(), any(), any(), any());
    }

    @Test void failingToSettleTheAuditDoesNotReportADeliveredMessageAsFailed() {
        when(coddy.send(any(), any(), any(), any())).thenReturn(new WebhookDelivery("900", "777", "888"));
        doAnswer(call -> call.getArgument(0)).doThrow(new IllegalStateException("db")).when(audits).save(any());
        assertEquals("888", service.send(auth, "123", "900", message("Olá")).messageId());
    }

    @Test void deniedOrUnlinkedGuildNeverReachesCoddy() {
        link.setActive(false);
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class,
            () -> service.delete(auth, "123", "900")).getStatusCode());
        when(access.authorize(auth, "456")).thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
        assertThrows(ResponseStatusException.class, () -> service.list(auth, "456"));
        assertThrows(ResponseStatusException.class, () -> service.send(auth, "456", "900", message("Olá")));
        verifyNoInteractions(coddy, audits);
    }

    @Test void rejectsMessagesOutsideDiscordLimitsBeforeAnyEffect() {
        rejects(message(" "));
        rejects(message("x".repeat(2001)));
        rejects(message(null, embed(null, null, null, null)));
        rejects(message(null, embed("x".repeat(257), null, null, null)));
        rejects(message(null, embed("T", null, "javascript:alert(1)", null)));
        rejects(message(null, embed("T", null, null, List.of(new EmbedField("Nome", " ", false)))));
        rejects(message(null, embed("T", null, null,
            Collections.nCopies(26, new EmbedField("Nome", "Valor", false)))));
        rejects(message(null, embed(null, "x".repeat(3001), null, null), embed(null, "x".repeat(3000), null, null)));
        rejects(message(null, Collections.nCopies(11, embed("T", null, null, null)).toArray(Embed[]::new)));
        rejects(new WebhookMessageRequest("Olá", "Discord", null, false, null));
        verifyNoInteractions(coddy, audits);
    }

    @Test void createValidatesNameChannelAndImageThenForwardsTheTrimmedName() {
        for (CreateWebhookRequest bad : List.of(
            new CreateWebhookRequest("777", " ", null),
            new CreateWebhookRequest("777", "Meu discord", null),
            new CreateWebhookRequest("abc", "Avisos", null),
            new CreateWebhookRequest("777", "Avisos", "https://example.test/a.png"),
            new CreateWebhookRequest("777", "Avisos", "data:image/svg+xml;base64,AAAA"))) {
            assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> service.create(auth, "123", bad)).getStatusCode());
        }
        verifyNoInteractions(coddy, audits);
        when(coddy.create(eq("123"), eq(42L), any()))
            .thenReturn(new Webhook("900", "Avisos", "777", "anuncios", null));
        service.create(auth, "123", new CreateWebhookRequest("777", " Avisos ", ""));
        verify(coddy).create("123", 42L, new CreateWebhookRequest("777", "Avisos", null));
        assertEquals("WEBHOOK_CREATED", savedActions.getLast());
    }
}
