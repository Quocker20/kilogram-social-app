package com.kilogram.backendcore.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JwtTokenProviderTest {

    static final String SECRET = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    JwtTokenProvider provider;

    @BeforeEach
    void setUp() {
        provider = new JwtTokenProvider();
        ReflectionTestUtils.setField(provider, "jwtSecret", SECRET);
        ReflectionTestUtils.setField(provider, "jwtExpirationDate", 3_600_000L);
        provider.init();
    }

    @Test
    void tokenCarriesTokenVersionClaim() {
        String token = provider.generateToken("alice", 3);

        Claims claims = provider.parse(token).orElseThrow();

        assertEquals("alice", claims.getSubject());
        assertEquals(3, provider.getTokenVersion(claims));
    }

    @Test
    void tokenWithoutTvClaimIsVersionZero() {
        Date now = new Date();
        String legacy = Jwts.builder()
                .setSubject("alice")
                .setIssuedAt(now)
                .setExpiration(new Date(now.getTime() + 60_000))
                .signWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8)), SignatureAlgorithm.HS256)
                .compact();

        Claims claims = provider.parse(legacy).orElseThrow();

        assertEquals(0, provider.getTokenVersion(claims));
    }

    @Test
    void invalidTokensParseToEmpty() {
        String good = provider.generateToken("alice", 0);
        String tampered = good.substring(0, good.length() - 2) + (good.endsWith("AA") ? "BB" : "AA");

        assertEquals(Optional.empty(), provider.parse("garbage"));
        assertEquals(Optional.empty(), provider.parse(tampered));
        assertEquals(Optional.empty(), provider.parse(""));
        assertEquals(Optional.empty(), provider.parse(null));
    }

    @Test
    void expiredTokenParsesToEmpty() {
        ReflectionTestUtils.setField(provider, "jwtExpirationDate", -1000L);
        String expired = provider.generateToken("alice", 0);

        assertTrue(provider.parse(expired).isEmpty());
    }
}
