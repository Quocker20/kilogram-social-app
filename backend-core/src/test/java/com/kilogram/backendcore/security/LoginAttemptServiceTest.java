package com.kilogram.backendcore.security;

import com.kilogram.backendcore.exception.TooManyRequestsException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoginAttemptServiceTest {

    static class MutableClock extends Clock {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");

        void advance(Duration d) { now = now.plus(d); }

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    MutableClock clock;
    LoginAttemptService service;

    @BeforeEach
    void setUp() {
        clock = new MutableClock();
        // maxPerUser=5, maxPerIp=20, window=15min, lock=15min
        service = new LoginAttemptService(5, 20, 15, 15, clock);
    }

    void fail(String user, String ip, int times) {
        for (int i = 0; i < times; i++) {
            service.checkAllowed(user, ip);
            service.onFailure(user, ip);
        }
    }

    @Test
    void fourFailuresStillAllowedFifthLocks() {
        fail("alice", "1.1.1.1", 4);
        assertDoesNotThrow(() -> service.checkAllowed("alice", "1.1.1.1"));

        service.onFailure("alice", "1.1.1.1");

        TooManyRequestsException ex = assertThrows(TooManyRequestsException.class,
                () -> service.checkAllowed("alice", "1.1.1.1"));
        assertTrue(ex.getRetryAfterSeconds() > 0 && ex.getRetryAfterSeconds() <= 15 * 60);
    }

    @Test
    void lockExpiresAfterLockMinutes() {
        fail("alice", "1.1.1.1", 5);
        assertThrows(TooManyRequestsException.class, () -> service.checkAllowed("alice", "1.1.1.1"));

        clock.advance(Duration.ofMinutes(15).plusSeconds(1));

        assertDoesNotThrow(() -> service.checkAllowed("alice", "1.1.1.1"));
    }

    @Test
    void retryAfterShrinksAsTimePasses() {
        fail("alice", "1.1.1.1", 5);
        long first = assertThrows(TooManyRequestsException.class,
                () -> service.checkAllowed("alice", "1.1.1.1")).getRetryAfterSeconds();

        clock.advance(Duration.ofMinutes(5));
        long later = assertThrows(TooManyRequestsException.class,
                () -> service.checkAllowed("alice", "1.1.1.1")).getRetryAfterSeconds();

        assertEquals(first - 300, later);
    }

    @Test
    void successResetsCounter() {
        fail("alice", "1.1.1.1", 4);
        service.onSuccess("alice");

        fail("alice", "1.1.1.1", 4);

        assertDoesNotThrow(() -> service.checkAllowed("alice", "1.1.1.1"));
    }

    @Test
    void failuresOutsideWindowDoNotAccumulate() {
        fail("alice", "1.1.1.1", 4);
        clock.advance(Duration.ofMinutes(16));
        fail("alice", "1.1.1.1", 4);

        assertDoesNotThrow(() -> service.checkAllowed("alice", "1.1.1.1"));
    }

    @Test
    void unknownUsernameIsLockedToo() {
        // the service has no notion of user existence: no enumeration possible
        fail("does-not-exist", "2.2.2.2", 5);

        assertThrows(TooManyRequestsException.class, () -> service.checkAllowed("does-not-exist", "2.2.2.2"));
    }

    @Test
    void usernameKeyIsCaseInsensitive() {
        fail("Alice", "1.1.1.1", 3);
        fail("ALICE", "1.1.1.2", 2);

        assertThrows(TooManyRequestsException.class, () -> service.checkAllowed("alice", "9.9.9.9"));
    }

    @Test
    void otherUserFromOtherIpIsUnaffected() {
        fail("alice", "1.1.1.1", 5);

        assertDoesNotThrow(() -> service.checkAllowed("bob", "3.3.3.3"));
    }

    @Test
    void ipIsLockedAfterTwentyFailuresAcrossManyUsernames() {
        for (int i = 0; i < 20; i++) {
            service.checkAllowed("user" + i, "6.6.6.6");
            service.onFailure("user" + i, "6.6.6.6");
        }

        assertThrows(TooManyRequestsException.class, () -> service.checkAllowed("brand-new", "6.6.6.6"));
        assertDoesNotThrow(() -> service.checkAllowed("brand-new", "7.7.7.7"));
    }

    @Test
    void successDoesNotClearIpCounter() {
        for (int i = 0; i < 19; i++) {
            service.onFailure("user" + i, "6.6.6.6");
        }
        service.onSuccess("legit");
        service.onFailure("another", "6.6.6.6");

        assertThrows(TooManyRequestsException.class, () -> service.checkAllowed("x", "6.6.6.6"));
    }
}
