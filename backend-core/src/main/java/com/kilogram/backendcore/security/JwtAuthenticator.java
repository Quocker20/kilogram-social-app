package com.kilogram.backendcore.security;

import io.jsonwebtoken.Claims;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Component;

import com.kilogram.backendcore.entity.User;

import java.util.Optional;

/**
 * Single place that turns a bearer token into an {@link org.springframework.security.core.Authentication},
 * shared by the HTTP filter and the STOMP interceptor.
 *
 * <p>A token is rejected when it cannot be parsed, the user no longer exists, the account is
 * disabled, or its {@code tv} claim no longer matches the user's token version.</p>
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class JwtAuthenticator {

    private final JwtTokenProvider jwtTokenProvider;
    private final CustomUserDetailsService customUserDetailsService;

    public Optional<UsernamePasswordAuthenticationToken> authenticate(String token) {
        Optional<Claims> parsed = jwtTokenProvider.parse(token);
        if (parsed.isEmpty()) {
            return Optional.empty();
        }
        Claims claims = parsed.get();

        UserDetails userDetails;
        try {
            userDetails = customUserDetailsService.loadUserByUsername(claims.getSubject());
        } catch (Exception ex) {
            log.debug("JWT subject could not be loaded: {}", ex.getMessage());
            return Optional.empty();
        }

        if (!userDetails.isEnabled()) {
            log.debug("Rejecting token of disabled account: {}", userDetails.getUsername());
            return Optional.empty();
        }

        int tokenVersion = jwtTokenProvider.getTokenVersion(claims);
        if (userDetails instanceof User user && user.getTokenVersion() != tokenVersion) {
            log.debug("Rejecting token with stale version for user: {}", userDetails.getUsername());
            return Optional.empty();
        }

        return Optional.of(new UsernamePasswordAuthenticationToken(
                userDetails, null, userDetails.getAuthorities()));
    }
}
