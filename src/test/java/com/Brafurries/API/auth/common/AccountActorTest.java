package com.Brafurries.API.auth.common;

import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.repository.user.UserRepository;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AccountActorTest {
    private final UserRepository users = mock(UserRepository.class);

    @AfterEach void clear() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    private User user(int id, String email, long version) {
        User user = new User(); user.setId(id); user.setEmail(email); user.setAuthVersion(version);
        return user;
    }

    @Test void signedRequestCannotResolveNewOwnerOfRecycledAddressAfterFilter() {
        var auth = new UsernamePasswordAuthenticationToken("old@example.org", "token", List.of());
        auth.setDetails(new TokenService.AccountClaims(7, 3L));
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
        SecurityContextHolder.getContext().setAuthentication(auth);
        when(users.findById(7)).thenReturn(Optional.of(user(7, "new@example.org", 4L)));
        when(users.findByIdForUpdate(7)).thenReturn(Optional.of(user(7, "new@example.org", 4L)));

        assertTrue(AccountActor.find(users, auth).isEmpty());
        assertTrue(AccountActor.find(users, "old@example.org").isEmpty());
        assertTrue(AccountActor.findLocked(users, auth).isEmpty());
        verify(users, never()).findByEmail(anyString());
        verify(users, never()).findByEmailForUpdate(anyString());
    }

    @Test void validSignedAndBasicActorsUseSameImmutableId() {
        User owner = user(7, "owner@example.org", 3L);
        when(users.findById(7)).thenReturn(Optional.of(owner));
        var auth = new UsernamePasswordAuthenticationToken("owner@example.org", "token", List.of());
        auth.setDetails(new TokenService.AccountClaims(7, 3L));
        var basic = new UsernamePasswordAuthenticationToken(
            new AccountActor.BasicUser(7, 3L, "owner@example.org", "hash", List.of()), "ignored", List.of());
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));

        assertSame(owner, AccountActor.find(users, auth).orElseThrow());
        assertSame(owner, AccountActor.find(users, basic).orElseThrow());
        verify(users, never()).findByEmail(anyString());
    }

    @Test void webPrincipalWithoutStableIdentityIsNotResolvedByEmail() {
        var auth = new UsernamePasswordAuthenticationToken("old@example.org", "token", List.of());
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
        SecurityContextHolder.getContext().setAuthentication(auth);
        assertTrue(AccountActor.find(users, auth).isEmpty());
        assertTrue(AccountActor.find(users, "old@example.org").isEmpty());
        verifyNoInteractions(users);
    }
}
