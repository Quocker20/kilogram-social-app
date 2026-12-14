package com.kilogram.backendcore.service.ai;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Calls the internal AI recommendation service. Never throws: any failure yields {@link Optional#empty()}
 * so callers can fall back to a non-personalised feed.
 *
 * <p>A light circuit breaker skips the AI service for {@value #OPEN_SECONDS}s after
 * {@value #FAILURE_THRESHOLD} consecutive failures, so a dead AI service does not cost a timeout per request.
 * (Per-instance state; fine for a single backend instance.)
 */
@Component
@Slf4j
public class AiRecommendationClient {

    static final int FAILURE_THRESHOLD = 3;
    static final long OPEN_SECONDS = 30;
    static final String TOKEN_HEADER = "X-Internal-Token";
    private static final String EXPLORE_PATH = "/api/v1/recommend/explore";

    private final RestTemplate restTemplate;
    private final String baseUrl;
    private final String token;
    private final Clock clock;

    private int consecutiveFailures = 0;
    private Instant openUntil = null;

    @Autowired
    public AiRecommendationClient(RestTemplate restTemplate,
                                  @Value("${app.ai-service.url:http://localhost:8001}") String baseUrl,
                                  @Value("${app.ai-service.token:}") String token) {
        this(restTemplate, baseUrl, token, Clock.systemUTC());
    }

    public AiRecommendationClient(RestTemplate restTemplate, String baseUrl, String token, Clock clock) {
        this.restTemplate = restTemplate;
        this.baseUrl = stripTrailingSlash(baseUrl);
        this.token = token == null ? "" : token;
        this.clock = clock;
    }

    /** @return recommended post ids (possibly empty), or empty when the AI service is unavailable/skipped. */
    public Optional<List<String>> fetchExploreIds(String userId, int limit) {
        if (isOpen()) {
            log.debug("AI service circuit open, skipping explore call");
            return Optional.empty();
        }

        URI uri = UriComponentsBuilder.fromUriString(baseUrl + EXPLORE_PATH)
                .queryParam("user_id", "{userId}")
                .queryParam("limit", limit)
                .encode()
                .buildAndExpand(userId)
                .toUri();

        HttpHeaders headers = new HttpHeaders();
        if (!token.isBlank()) {
            headers.set(TOKEN_HEADER, token);
        }

        try {
            ResponseEntity<Map<String, List<String>>> response = restTemplate.exchange(
                    uri, HttpMethod.GET, new HttpEntity<>(headers),
                    new ParameterizedTypeReference<Map<String, List<String>>>() {});
            recordSuccess();
            Map<String, List<String>> body = response.getBody();
            if (body == null || body.get("postIds") == null) {
                return Optional.empty();
            }
            return Optional.of(body.get("postIds"));
        } catch (Exception e) {
            recordFailure();
            log.warn("AI service explore call failed ({}): {}", uri.getPath(), e.toString());
            return Optional.empty();
        }
    }

    private synchronized boolean isOpen() {
        if (openUntil == null) return false;
        if (clock.instant().isBefore(openUntil)) return true;
        // half-open: allow a probe; one more failure re-opens immediately
        openUntil = null;
        consecutiveFailures = FAILURE_THRESHOLD - 1;
        return false;
    }

    private synchronized void recordSuccess() {
        consecutiveFailures = 0;
        openUntil = null;
    }

    private synchronized void recordFailure() {
        consecutiveFailures++;
        if (consecutiveFailures >= FAILURE_THRESHOLD) {
            openUntil = clock.instant().plus(Duration.ofSeconds(OPEN_SECONDS));
            log.warn("AI service failed {} times in a row; skipping it for {}s", consecutiveFailures, OPEN_SECONDS);
        }
    }

    private static String stripTrailingSlash(String url) {
        if (url == null) return "";
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
