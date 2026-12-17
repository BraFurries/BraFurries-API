package com.Brafurries.API.config;

import com.Brafurries.API.auth.common.TokenService;
import com.Brafurries.API.auth.common.AccountActor;
import com.Brafurries.API.entity.user.UserTokenType;
import com.Brafurries.API.repository.user.UserRepository;
import com.Brafurries.API.repository.user.UserTokenRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@RequiredArgsConstructor
public class BearerTokenAuthenticationFilter extends OncePerRequestFilter {

    private final TokenService tokenService;
    private final UserRepository userRepository;
    private final UserTokenRepository userTokenRepository;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
        throws ServletException, IOException {
        String authorizationHeader = request.getHeader("Authorization");

        if (authorizationHeader != null && authorizationHeader.startsWith("Bearer ")) {
            String token = authorizationHeader.substring(7).trim();
            // Invalid bearer credentials must not reuse a previous session.
            SecurityContextHolder.clearContext();
            Authentication authentication = tokenService.authenticateAccessToken(token);
            if (authentication != null && isAccountAllowed(authentication)) {
                SecurityContextHolder.getContext().setAuthentication(authentication);
            }
        } else {
            Authentication existing = SecurityContextHolder.getContext().getAuthentication();
            boolean accountRoute = request.getServletPath().startsWith("/user/")
                || request.getServletPath().startsWith("/admin/")
                || request.getServletPath().startsWith("/events");
            if ((existing instanceof org.springframework.security.authentication.UsernamePasswordAuthenticationToken
                && !isAccountAllowed(existing))
                || (accountRoute && existing instanceof org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken)) {
                SecurityContextHolder.clearContext();
            }
        }

        filterChain.doFilter(request, response);
    }

    private boolean isAccountAllowed(Authentication authentication) {
        TokenService.AccountClaims signedVersion = AccountActor.claims(authentication);
        if (signedVersion == null) return false;

        return userRepository.findById(signedVersion.userId())
            .map(user -> AccountActor.matches(user, authentication, signedVersion)
                && !userTokenRepository.existsByUserAndTypeAndUsedAtIsNullAndRevokedAtIsNull(
                    user, UserTokenType.EMAIL_VERIFICATION))
            .orElse(false);
    }
}
