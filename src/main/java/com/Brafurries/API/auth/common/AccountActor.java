package com.Brafurries.API.auth.common;

import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.repository.user.UserRepository;
import java.util.Collection;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;

/** Resolve website actors by immutable account ID, rather than reusable login address. */
public final class AccountActor {
    private AccountActor() {}

    public static TokenService.AccountClaims claims(Authentication auth) {
        if (auth == null || !auth.isAuthenticated()) return null;
        if (auth.getDetails() instanceof TokenService.AccountClaims signed) return signed;
        if (auth.getPrincipal() instanceof BasicUser basic) return basic.claims;
        return null;
    }

    public static Optional<User> find(UserRepository users, Authentication auth) {
        return resolve(users, auth, false);
    }

    public static Optional<User> findLocked(UserRepository users, Authentication auth) {
        return resolve(users, auth, true);
    }

    public static Optional<User> find(UserRepository users, String principal) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null) {
            if (!Objects.equals(normalize(principal), normalize(auth.getName()))) return Optional.empty();
            return find(users, auth);
        }
        // Direct non-HTTP legacy callers only. Never resolve a web actor by email.
        if (RequestContextHolder.getRequestAttributes() != null) return Optional.empty();
        return users.findByEmail(normalize(principal));
    }

    private static Optional<User> resolve(UserRepository users, Authentication auth, boolean locked) {
        if (auth == null || auth.getName() == null || auth.getName().isBlank()) return Optional.empty();
        TokenService.AccountClaims identity = claims(auth);
        if (identity == null) {
            if (RequestContextHolder.getRequestAttributes() != null) return Optional.empty();
            return locked ? users.findByEmailForUpdate(normalize(auth.getName())) : users.findByEmail(normalize(auth.getName()));
        }
        Optional<User> owner = locked ? users.findByIdForUpdate(identity.userId()) : users.findById(identity.userId());
        return owner.filter(user -> matches(user, auth, identity));
    }

    public static boolean matches(User user, Authentication auth, TokenService.AccountClaims identity) {
        return user.getId() != null && user.getId() == identity.userId()
            && user.getMergedIntoUser() == null
            && user.getAuthVersion() != null && user.getAuthVersion() == identity.longValue()
            && Objects.equals(normalize(user.getEmail()), normalize(auth.getName()));
    }

    private static String normalize(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    /** Basic remains supported; authentication carries the same immutable identity as JWT. */
    public static final class BasicUser extends org.springframework.security.core.userdetails.User {
        private final TokenService.AccountClaims claims;
        public BasicUser(Integer id, long version, String username, String password,
                         Collection<? extends GrantedAuthority> authorities) {
            super(username, password, authorities);
            this.claims = new TokenService.AccountClaims(id, version);
        }
    }
}
