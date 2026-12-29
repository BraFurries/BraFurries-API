package com.Brafurries.API.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.notNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.Brafurries.API.entity.event.Event;
import com.Brafurries.API.entity.misc.Locale;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.repository.event.EventRepository;
import com.Brafurries.API.repository.event.EventSchedulingRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class PublicControllerTest {
    private final EventRepository events = mock(EventRepository.class);
    private final EventSchedulingRepository schedules = mock(EventSchedulingRepository.class);
    private final PublicController controller = new PublicController(events, schedules);

    @Test
    void detailLeavesOutWhatNeedsAnAccount() throws Exception {
        Event event = event(true);
        when(events.findWithLocaleById(10)).thenReturn(Optional.of(event));
        var schedule = schedule(LocalDateTime.now().minusDays(1));
        when(schedules.findLatestSchedulesByEventIds(any())).thenReturn(List.of(schedule));

        var detail = controller.getPublicEvent(10);
        String json = new ObjectMapper().registerModule(new JavaTimeModule()).writeValueAsString(detail);

        assertTrue(detail.ended());
        assertTrue(detail.hasGroupChat());
        assertEquals("Fulano", detail.hostName());
        assertTrue(json.contains("\"eventName\":\"Meet\""));
        assertFalse(json.contains("Rua Secreta"));
        assertFalse(json.contains("t.me/segredo"));
        assertFalse(json.contains("host@example.test"));
        assertFalse(json.contains("staff"));
    }

    @Test
    void detailHidesPendingAndRejectedEvents() {
        for (Boolean approved : new Boolean[]{null, false}) {
            when(events.findWithLocaleById(10)).thenReturn(Optional.of(event(approved)));
            assertEquals(404, assertThrows(ResponseStatusException.class,
                () -> controller.getPublicEvent(10)).getStatusCode().value());
        }
    }

    @Test
    void upcomingOnlyAppliesWhenAsked() {
        controller.getPublicEvents(null, null, null, null, null);
        verify(events).findApprovedWithFilters(isNull(), isNull(), isNull(), isNull(), isNull(), isNull());
        controller.getPublicEvents(null, null, null, null, true);
        verify(events).findApprovedWithFilters(isNull(), isNull(), isNull(), isNull(), isNull(), notNull());
    }

    private static Event event(Boolean approved) {
        User host = new User();
        host.setDisplayName("Fulano");
        host.setEmail("host@example.test");
        Event event = new Event();
        event.setId(10);
        event.setApproved(approved);
        event.setEventName("Meet");
        event.setLocale(new Locale());
        event.setHostUser(host);
        event.setAddress("Rua Secreta, 1");
        event.setGroupChatLink("https://t.me/segredo");
        return event;
    }

    private static EventSchedulingRepository.LatestEventScheduleProjection schedule(LocalDateTime ending) {
        var schedule = mock(EventSchedulingRepository.LatestEventScheduleProjection.class);
        when(schedule.getEventId()).thenReturn(10);
        when(schedule.getEndingDatetime()).thenReturn(ending);
        return schedule;
    }
}
