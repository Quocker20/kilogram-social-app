package com.kilogram.backendcore.config;

import com.kilogram.backendcore.entity.User;
import com.kilogram.backendcore.security.CustomUserDetailsService;
import com.kilogram.backendcore.security.JwtAuthenticator;
import com.kilogram.backendcore.security.JwtTokenProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WebSocketAuthInterceptorTest {

    static final String SECRET = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    CustomUserDetailsService userDetailsService = mock(CustomUserDetailsService.class);
    MessageChannel channel = mock(MessageChannel.class);
    JwtTokenProvider provider;
    WebSocketAuthInterceptor interceptor;

    @BeforeEach
    void setUp() {
        provider = new JwtTokenProvider();
        ReflectionTestUtils.setField(provider, "jwtSecret", SECRET);
        ReflectionTestUtils.setField(provider, "jwtExpirationDate", 3_600_000L);
        provider.init();
        interceptor = new WebSocketAuthInterceptor(new JwtAuthenticator(provider, userDetailsService));
    }

    User user(boolean active, int tv) {
        return User.builder().id("u1").username("alice").password("x").displayName("Alice")
                .dob(LocalDate.of(2000, 1, 1)).isActive(active).tokenVersion(tv).build();
    }

    Message<?> connect(String authHeader) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        if (authHeader != null) {
            accessor.setNativeHeader("Authorization", authHeader);
        }
        accessor.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }

    Message<?> frame(StompCommand command, String destination, boolean withUser) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(command);
        accessor.setDestination(destination);
        if (withUser) {
            User u = user(true, 0);
            accessor.setUser(new UsernamePasswordAuthenticationToken(u, null, u.getAuthorities()));
        }
        accessor.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }

    // ---- CONNECT ----

    @Test
    void connectWithoutAuthorizationHeaderIsRejected() {
        assertThrows(MessagingException.class, () -> interceptor.preSend(connect(null), channel));
    }

    @Test
    void connectWithGarbageTokenIsRejected() {
        assertThrows(MessagingException.class, () -> interceptor.preSend(connect("Bearer garbage"), channel));
    }

    @Test
    void connectWithDisabledUserIsRejected() {
        when(userDetailsService.loadUserByUsername("alice")).thenReturn(user(false, 0));

        assertThrows(MessagingException.class,
                () -> interceptor.preSend(connect("Bearer " + provider.generateToken("alice", 0)), channel));
    }

    @Test
    void connectWithStaleTokenVersionIsRejected() {
        when(userDetailsService.loadUserByUsername("alice")).thenReturn(user(true, 2));

        assertThrows(MessagingException.class,
                () -> interceptor.preSend(connect("Bearer " + provider.generateToken("alice", 1)), channel));
    }

    @Test
    void connectWithValidTokenSetsUser() {
        when(userDetailsService.loadUserByUsername("alice")).thenReturn(user(true, 2));
        Message<?> message = connect("Bearer " + provider.generateToken("alice", 2));

        Message<?> result = interceptor.preSend(message, channel);

        assertSame(message, result);
        StompHeaderAccessor accessor = StompHeaderAccessor.wrap(result);
        assertNotNull(accessor.getUser());
        assertEquals("alice", accessor.getUser().getName());
    }

    // ---- SUBSCRIBE / SEND ----

    @Test
    void subscribeToBroadcastTopicIsRejected() {
        assertThrows(MessagingException.class,
                () -> interceptor.preSend(frame(StompCommand.SUBSCRIBE, "/topic/x", true), channel));
    }

    @Test
    void subscribeWithoutUserIsRejected() {
        assertThrows(MessagingException.class,
                () -> interceptor.preSend(frame(StompCommand.SUBSCRIBE, "/user/topic/notifications", false), channel));
    }

    @Test
    void subscribeToOwnUserDestinationPasses() {
        Message<?> message = frame(StompCommand.SUBSCRIBE, "/user/topic/notifications", true);

        assertSame(message, interceptor.preSend(message, channel));
    }

    @Test
    void sendToAppWithoutUserIsRejectedButPassesWithUser() {
        assertThrows(MessagingException.class,
                () -> interceptor.preSend(frame(StompCommand.SEND, "/app/chat.send", false), channel));

        Message<?> ok = frame(StompCommand.SEND, "/app/chat.send", true);
        assertSame(ok, interceptor.preSend(ok, channel));
    }
}
