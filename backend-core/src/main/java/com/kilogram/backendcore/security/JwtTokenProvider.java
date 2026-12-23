package com.kilogram.backendcore.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.util.Date;
import java.util.Optional;

/**
 * Utility component responsible for generating, parsing, and validating JSON Web Tokens (JWT).
 *
 * <p>Every token carries a {@code tv} (token version) claim. It must equal the user's current
 * {@code tokenVersion}, so bumping that counter (password change, deactivation) revokes all
 * previously issued tokens.</p>
 */
@Component
@Slf4j
public class JwtTokenProvider {

    static final String TOKEN_VERSION_CLAIM = "tv";

    @Value("${app.jwt.secret}")
    private String jwtSecret;

    @Value("${app.jwt.expiration-milliseconds}")
    private long jwtExpirationDate;

    private Key key;

    @PostConstruct
    public void init() {
        this.key = Keys.hmacShaKeyFor(jwtSecret.getBytes(StandardCharsets.UTF_8));
    }

    public String generateToken(String username, int tokenVersion) {
        Date currentDate = new Date();
        Date expireDate = new Date(currentDate.getTime() + jwtExpirationDate);

        return Jwts.builder()
                .setSubject(username)
                .claim(TOKEN_VERSION_CLAIM, tokenVersion)
                .setIssuedAt(currentDate)
                .setExpiration(expireDate)
                .signWith(key, SignatureAlgorithm.HS256)
                .compact();
    }

    /** Verifies signature and expiry; returns the claims, or empty when the token is invalid in any way. */
    public Optional<Claims> parse(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(Jwts.parserBuilder()
                    .setSigningKey(key)
                    .build()
                    .parseClaimsJws(token)
                    .getBody());
        } catch (ExpiredJwtException ex) {
            log.debug("Expired JWT token: {}", ex.getMessage());
        } catch (JwtException | IllegalArgumentException ex) {
            log.debug("Invalid JWT token: {}", ex.getMessage());
        }
        return Optional.empty();
    }

    /** Token version embedded in the token; tokens issued before the claim existed count as version 0. */
    public int getTokenVersion(Claims claims) {
        Object value = claims.get(TOKEN_VERSION_CLAIM);
        return value instanceof Number number ? number.intValue() : 0;
    }
}
