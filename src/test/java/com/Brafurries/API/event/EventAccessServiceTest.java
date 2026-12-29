package com.Brafurries.API.event;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import com.Brafurries.API.entity.event.Event;
import com.Brafurries.API.repository.event.EventRepository;
import com.Brafurries.API.repository.event.EventStaffRepository;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

@ExtendWith(MockitoExtension.class)
class EventAccessServiceTest {

    @Mock
    private EventRepository eventRepository;

    @Mock
    private EventStaffRepository eventStaffRepository;

    @InjectMocks
    private EventAccessService service;

    @Test
    void roleAdminCanDeleteEvent() {
        assertTrue(service.canDeleteEvent(authentication("ROLE_ADMIN"), 10));
    }

    @Test
    void explicitDeleteAuthoritiesCanDeleteEvent() {
        assertTrue(service.canDeleteEvent(authentication("admin:full"), 10));
        assertTrue(service.canDeleteEvent(authentication("events:delete"), 10));
    }

    @Test
    void hostCanDeleteOwnEvent() {
        when(eventRepository.existsByIdAndHostUserId(10, 7)).thenReturn(true);

        assertTrue(service.canDeleteEvent(authentication("events:edit"), 10));
    }

    @Test
    void ordinaryNonHostCannotDeleteEvent() {
        assertFalse(service.canDeleteEvent(authentication("events:edit"), 10));
    }

    @Test
    void nobodyViewsEventDetailsWithoutAnAccount() {
        assertFalse(service.canViewEvent(null, event(true)));
        assertFalse(service.canViewEvent(new UsernamePasswordAuthenticationToken("anonymousUser", "x", List.of()), event(true)));
    }

    @Test
    void anyAccountViewsApprovedEvent() {
        assertTrue(service.canViewEvent(authentication("ROLE_USER"), event(true)));
    }

    @Test
    void pendingAndRejectedEventsAreHiddenFromOtherAccounts() {
        assertFalse(service.canViewEvent(authentication("ROLE_USER"), event(null)));
        assertFalse(service.canViewEvent(authentication("ROLE_USER"), event(false)));
    }

    @Test
    void hostStaffAndReviewersViewPendingEvent() {
        assertTrue(service.canViewEvent(authentication("ROLE_ADMIN"), event(null)));
        assertTrue(service.canViewEvent(authentication("events:manage"), event(null)));

        when(eventStaffRepository.existsByEventIdAndUserId(10, 7)).thenReturn(true);
        assertTrue(service.canViewEvent(authentication("ROLE_USER"), event(null)));

        when(eventRepository.existsByIdAndHostUserId(10, 7)).thenReturn(true);
        assertTrue(service.canViewEvent(authentication("ROLE_USER"), event(false)));
    }

    private Event event(Boolean approved) {
        Event event = new Event();
        event.setId(10);
        event.setApproved(approved);
        return event;
    }

    private UsernamePasswordAuthenticationToken authentication(String authority) {
        var auth = new UsernamePasswordAuthenticationToken(
            "user@example.com",
            "ignored",
            List.of(new SimpleGrantedAuthority(authority))
        );
        auth.setDetails(new com.Brafurries.API.auth.common.TokenService.AccountClaims(7, 0));
        return auth;
    }
}
