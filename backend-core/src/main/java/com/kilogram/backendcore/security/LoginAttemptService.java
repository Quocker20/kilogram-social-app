package com.kilogram.backendcore.security;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.kilogram.backendcore.exception.TooManyRequestsException;

/**
 * In-memory brute-force protection for the login endpoint.
 *
 * <p>Failures are counted per (lower-cased) username and per client IP inside a sliding window that
 * restarts when it expires. Reaching the limit locks that key for {@code lockMinutes}. Unknown
 * usernames are counted exactly like known ones, so a lockout reveals nothing about which accounts exist.</p>
 *
 * <p>TODO: state lives in this JVM only (lost on restart, not shared between instances). If the backend is
 * scaled out, move the counters to Redis (INCR + EXPIRE).</p>
 */
@Service
public class LoginAttemptService {

    /** Upper bound on tracked keys per map; once reached, new keys are not tracked until old ones expire. */
    static final int MAX_TRACKED_KEYS = 100_000;

    private record Entry(int failures, Instant windowStart, Instant lockedUntil) {}

    private final int maxFailuresPerUser;
    private final int maxFailuresPerIp;
    private final Duration window;
    private final Duration lockDuration;
    private final Clock clock;

    private final ConcurrentHashMap<String, Entry> byUser = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Entry> byIp = new ConcurrentHashMap<>();

    @Autowired
    public LoginAttemptService(
            @Value("${app.security.login.max-failures-per-user:5}") int maxFailuresPerUser,
            @Value("${app.security.login.max-failures-per-ip:20}") int maxFailuresPerIp,
            @Value("${app.security.login.window-minutes:15}") long windowMinutes,
            @Value("${app.security.login.lock-minutes:15}") long lockMinutes) {
        this(maxFailuresPerUser, maxFailuresPerIp, windowMinutes, lockMinutes, Clock.systemUTC());
    }

    LoginAttemptService(int maxFailuresPerUser, int maxFailuresPerIp, long windowMinutes, long lockMinutes, Clock clock) {
        this.maxFailuresPerUser = maxFailuresPerUser;
        this.maxFailuresPerIp = maxFailuresPerIp;
        this.window = Duration.ofMinutes(windowMinutes);
        this.lockDuration = Duration.ofMinutes(lockMinutes);
        this.clock = clock;
    }

    /** Throws {@link TooManyRequestsException} when either the username or the IP is currently locked. */
    public void checkAllowed(String username, String ip) {
        Instant now = clock.instant();
        long retry = Math.max(remainingLockSeconds(byUser.get(userKey(username)), now),
                remainingLockSeconds(byIp.get(ipKey(ip)), now));
        if (retry > 0) {
            throw new TooManyRequestsException(retry);
        }
    }

    public void onFailure(String username, String ip) {
        Instant now = clock.instant();
        recordFailure(byUser, userKey(username), maxFailuresPerUser, now);
        recordFailure(byIp, ipKey(ip), maxFailuresPerIp, now);
    }

    /** Clears the username counter; the IP counter is deliberately kept so one valid login cannot reset an attack. */
    public void onSuccess(String username) {
        byUser.remove(userKey(username));
    }

    private void recordFailure(ConcurrentHashMap<String, Entry> map, String key, int max, Instant now) {
        if (map.size() >= MAX_TRACKED_KEYS && !map.containsKey(key)) {
            purgeExpired(map, now);
            if (map.size() >= MAX_TRACKED_KEYS) {
                return; // fail open for new keys rather than evict live locks
            }
        }
        map.compute(key, (k, current) -> {
            if (current == null || isExpired(current, now)) {
                current = new Entry(0, now, null);
            }
            int failures = current.failures() + 1;
            Instant lockedUntil = current.lockedUntil();
            if (lockedUntil == null && failures >= max) {
                lockedUntil = now.plus(lockDuration);
            }
            return new Entry(failures, current.windowStart(), lockedUntil);
        });
    }

    private boolean isExpired(Entry entry, Instant now) {
        if (entry.lockedUntil() != null) {
            return !now.isBefore(entry.lockedUntil());
        }
        return !now.isBefore(entry.windowStart().plus(window));
    }

    private long remainingLockSeconds(Entry entry, Instant now) {
        if (entry == null || entry.lockedUntil() == null || !now.isBefore(entry.lockedUntil())) {
            return 0;
        }
        long millis = Duration.between(now, entry.lockedUntil()).toMillis();
        return Math.max(1, (millis + 999) / 1000);
    }

    private void purgeExpired(ConcurrentHashMap<String, Entry> map, Instant now) {
        map.entrySet().removeIf(e -> isExpired(e.getValue(), now));
    }

    private static String userKey(String username) {
        return username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
    }

    private static String ipKey(String ip) {
        return ip == null ? "" : ip;
    }
}
