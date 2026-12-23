package com.kilogram.backendcore.config;

import com.kilogram.backendcore.security.JwtAuthenticator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * STOMP ChannelInterceptor - authenticates the CONNECT frame and guards the other client frames.
 *
 * <p>Because WebSocket does not retain HTTP headers after the handshake, clients send the JWT in the
 * STOMP CONNECT frame header "Authorization". A missing/invalid/revoked token (unknown or disabled user,
 * stale token version) aborts the connection with a STOMP ERROR instead of silently connecting anonymously.</p>
 *
 * <p>After CONNECT, clients may only SUBSCRIBE to {@code /user/**} destinations (their own queues) and
 * SEND to {@code /app/**} while authenticated.</p>
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class WebSocketAuthInterceptor implements ChannelInterceptor {

    private static final String USER_DESTINATION_PREFIX = "/user/";
    private static final String APP_DESTINATION_PREFIX = "/app/";

    private final JwtAuthenticator jwtAuthenticator;

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor =
                MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);

        if (accessor == null || accessor.getCommand() == null) {
            return message;
        }

        StompCommand command = accessor.getCommand();

        if (StompCommand.CONNECT.equals(command)) {
            String authHeader = accessor.getFirstNativeHeader("Authorization");
            log.debug("WebSocket CONNECT received, Authorization header present: {}",
                    StringUtils.hasText(authHeader));

            if (!StringUtils.hasText(authHeader) || !authHeader.startsWith("Bearer ")) {
                throw new MessagingException("Unauthorized");
            }

            UsernamePasswordAuthenticationToken authentication = jwtAuthenticator
                    .authenticate(authHeader.substring(7))
                    .orElseThrow(() -> new MessagingException("Unauthorized"));

            // Spring routes /user/{username}/... destinations based on this principal
            accessor.setUser(authentication);
            log.debug("WebSocket authenticated for user: {}", authentication.getName());
        } else if (StompCommand.SUBSCRIBE.equals(command)) {
            String destination = accessor.getDestination();
            if (accessor.getUser() == null
                    || destination == null
                    || !destination.startsWith(USER_DESTINATION_PREFIX)) {
                throw new MessagingException("Unauthorized");
            }
        } else if (StompCommand.SEND.equals(command)) {
            String destination = accessor.getDestination();
            if (accessor.getUser() == null
                    || (destination != null && !destination.startsWith(APP_DESTINATION_PREFIX))) {
                throw new MessagingException("Unauthorized");
            }
        }

        return message;
    }
}
