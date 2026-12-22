package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.GuildAutomationDtos.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.Brafurries.API.user.GuildManagementAccessService.AuthorizedGuild;
import com.Brafurries.API.user.dto.GuildManagementDtos.*;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;

class GuildAutomationServiceTest {
    private static final String GUILD = "123456789012345678";
    private final Authentication auth = mock(Authentication.class);
    private GuildManagementAccessService access;
    private GuildAutomationStore store;
    private GuildSettingsAuditor auditor;
    private GuildAutomationService service;

    @BeforeEach
    void setUp() {
        access = mock(GuildManagementAccessService.class);
        store = mock(GuildAutomationStore.class);
        auditor = mock(GuildSettingsAuditor.class);
        GuildResources resources = new GuildResources(GUILD,
            List.of(new GuildRole("900000000000000001", "Artistas", 10, false, true)),
            List.of(new GuildChannel("800000000000000001", "galeria", "forum", null),
                new GuildChannel("800000000000000002", "voz", "voice", null)),
            List.of(), new BotCapabilities(true, true, true, List.of()));
        when(access.authorize(auth, GUILD)).thenReturn(new AuthorizedGuild(42L, resources));
        service = new GuildAutomationService(access, store, auditor);
    }

    private static ThreadAutomationsRequest request(boolean enabled, List<String> channels, List<HashtagMapping> mappings,
                                                    boolean ownerOnly, List<String> forums) {
        return new ThreadAutomationsRequest(new HashtagMentionsRequest(enabled, channels, null, mappings),
            new ThreadOwnerOnlyRequest(ownerOnly, forums));
    }

    private HttpStatus status(Runnable call) {
        return HttpStatus.valueOf(assertThrows(ResponseStatusException.class, call::run).getStatusCode().value());
    }

    @Test
    void savesValidSettingsAndRecordsActivity() {
        var request = request(true, List.of("800000000000000001"),
            List.of(new HashtagMapping("arte", "900000000000000001")), true, List.of("800000000000000001"));
        service.updateThreads(auth, GUILD, request);
        verify(store).write(Long.parseLong(GUILD), request);
        verify(auditor).record(eq(auth), eq(GUILD), eq("thread-automations"), anyMap());
    }

    @Test
    void rejectsChannelsAndRolesFromElsewhereOrWithoutThreads() {
        HashtagMapping art = new HashtagMapping("arte", "900000000000000001");
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(() -> service.updateThreads(auth, GUILD,
            request(false, List.of("800000000000000002"), List.of(art), false, List.of()))));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(() -> service.updateThreads(auth, GUILD,
            request(false, List.of("999"), List.of(art), false, List.of()))));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(() -> service.updateThreads(auth, GUILD,
            request(false, List.of("800000000000000001"), List.of(new HashtagMapping("arte", "1")), false, List.of()))));
        verifyNoInteractions(store, auditor);
    }

    @Test
    void validatesWordsAndWhatAnEnabledFeatureNeeds() {
        String forum = "800000000000000001";
        String role = "900000000000000001";
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> service.updateThreads(auth, GUILD,
            request(false, List.of(forum), List.of(new HashtagMapping("duas palavras", role)), false, List.of()))));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(() -> service.updateThreads(auth, GUILD,
            request(false, List.of(forum), List.of(new HashtagMapping("arte", role), new HashtagMapping("#Arte", role)), false, List.of()))));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(() -> service.updateThreads(auth, GUILD,
            request(true, List.of(), List.of(), false, List.of()))));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(() -> service.updateThreads(auth, GUILD,
            request(false, List.of(), List.of(), true, List.of()))));
        verifyNoInteractions(store);
    }

    @Test
    void birthdayMessageNeedsTheUsersPlaceholderAndBlankRestoresTheDefault() {
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(() ->
            service.updateBirthdayMessage(auth, GUILD, new BirthdayMessageRequest("Parabéns a todos!"))));
        service.updateBirthdayMessage(auth, GUILD, new BirthdayMessageRequest("  Feliz aniversário, {users}!  "));
        verify(store).writeBirthdayMessage(Long.parseLong(GUILD), "Feliz aniversário, {users}!");
        service.updateBirthdayMessage(auth, GUILD, new BirthdayMessageRequest("   "));
        verify(store).writeBirthdayMessage(Long.parseLong(GUILD), null);
        verify(auditor, times(2)).record(auth, GUILD, "birthday-message", null);
        assertEquals(GuildAutomationService.DEFAULT_BIRTHDAY_MESSAGE,
            service.birthdayMessage(auth, GUILD).defaultMessage());
    }

    @Test
    void auditorRefusesUnknownAreas() {
        GuildSettingsAuditor real = new GuildSettingsAuditor(null, null, null);
        assertThrows(IllegalArgumentException.class, () -> real.record(auth, GUILD, "anything", null));
    }
}
