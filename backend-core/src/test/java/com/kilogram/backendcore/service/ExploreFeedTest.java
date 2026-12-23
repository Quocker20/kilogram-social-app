package com.kilogram.backendcore.service;

import com.kilogram.backendcore.dto.response.PostResponse;
import com.kilogram.backendcore.entity.Post;
import com.kilogram.backendcore.entity.User;
import com.kilogram.backendcore.repository.LikeRepository;
import com.kilogram.backendcore.repository.PostRepository;
import com.kilogram.backendcore.repository.UserRepository;
import com.kilogram.backendcore.service.ai.AiRecommendationClient;
import com.kilogram.backendcore.service.impl.PostServiceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** WP-C / H1: AI call config + resilience, explore fallback, no transaction around the HTTP call. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ExploreFeedTest {

    // ------------------------------------------------------------ AiRecommendationClient (real, MockRestServiceServer)

    static final class MutableClock extends Clock {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        void advance(Duration d) { now = now.plus(d); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private static final String EXPLORE = "http://ai.test:9001/api/v1/recommend/explore";

    @Test
    void client_usesConfiguredUrl_encodesUserId_sendsInternalToken() {
        RestTemplate rt = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(rt).build();
        AiRecommendationClient client = new AiRecommendationClient(rt, "http://ai.test:9001", "s3cret", new MutableClock());
        server.expect(requestTo(EXPLORE + "?user_id=u%26x%3D1&limit=10"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("X-Internal-Token", "s3cret"))
                .andRespond(withSuccess("{\"postIds\":[\"p1\",\"p2\"]}", MediaType.APPLICATION_JSON));

        Optional<List<String>> ids = client.fetchExploreIds("u&x=1", 10);

        assertThat(ids).contains(List.of("p1", "p2"));
        server.verify();
    }

    @Test
    void client_noTokenConfigured_sendsNoHeader() {
        RestTemplate rt = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(rt).build();
        AiRecommendationClient client = new AiRecommendationClient(rt, "http://ai.test:9001/", "", new MutableClock());
        server.expect(requestTo(EXPLORE + "?user_id=u1&limit=5"))
                .andExpect(request -> assertThat(request.getHeaders().containsHeader("X-Internal-Token")).isFalse())
                .andRespond(withSuccess("{\"postIds\":[]}", MediaType.APPLICATION_JSON));

        assertThat(client.fetchExploreIds("u1", 5)).contains(List.of());
        server.verify();
    }

    @Test
    void client_serverError_returnsEmpty() {
        RestTemplate rt = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(rt).build();
        AiRecommendationClient client = new AiRecommendationClient(rt, "http://ai.test:9001", "", new MutableClock());
        server.expect(ExpectedCount.once(), requestTo(EXPLORE + "?user_id=u1&limit=5")).andRespond(withServerError());

        assertThat(client.fetchExploreIds("u1", 5)).isEmpty();
        server.verify();
    }

    @Test
    void client_threeConsecutiveFailures_opensBreakerFor30Seconds() {
        RestTemplate rt = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(rt).build();
        MutableClock clock = new MutableClock();
        AiRecommendationClient client = new AiRecommendationClient(rt, "http://ai.test:9001", "", clock);
        server.expect(ExpectedCount.times(3), requestTo(EXPLORE + "?user_id=u1&limit=5")).andRespond(withServerError());

        for (int i = 0; i < 3; i++) assertThat(client.fetchExploreIds("u1", 5)).isEmpty();
        // 4th call: breaker open -> must NOT hit the server (a 4th request would fail the mock server)
        assertThat(client.fetchExploreIds("u1", 5)).isEmpty();
        clock.advance(Duration.ofSeconds(29));
        assertThat(client.fetchExploreIds("u1", 5)).isEmpty();
        server.verify();

        // after 30s the breaker half-opens and the AI service is tried again
        clock.advance(Duration.ofSeconds(2));
        server.reset();
        server.expect(ExpectedCount.once(), requestTo(EXPLORE + "?user_id=u1&limit=5"))
                .andRespond(withSuccess("{\"postIds\":[\"p9\"]}", MediaType.APPLICATION_JSON));
        assertThat(client.fetchExploreIds("u1", 5)).contains(List.of("p9"));
        server.verify();
    }

    @Test
    void client_successResetsFailureCounter() {
        RestTemplate rt = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(rt).build();
        AiRecommendationClient client = new AiRecommendationClient(rt, "http://ai.test:9001", "", new MutableClock());
        String uri = EXPLORE + "?user_id=u1&limit=5";
        server.expect(requestTo(uri)).andRespond(withServerError());
        server.expect(requestTo(uri)).andRespond(withServerError());
        server.expect(requestTo(uri)).andRespond(withSuccess("{\"postIds\":[\"p1\"]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(uri)).andRespond(withServerError());
        server.expect(requestTo(uri)).andRespond(withServerError());
        server.expect(requestTo(uri)).andRespond(withSuccess("{\"postIds\":[\"p2\"]}", MediaType.APPLICATION_JSON));

        client.fetchExploreIds("u1", 5);
        client.fetchExploreIds("u1", 5);
        assertThat(client.fetchExploreIds("u1", 5)).contains(List.of("p1"));
        client.fetchExploreIds("u1", 5);
        client.fetchExploreIds("u1", 5);
        assertThat(client.fetchExploreIds("u1", 5)).contains(List.of("p2")); // 2+2 failures never tripped the breaker
        server.verify();
    }

    // ------------------------------------------------------------ PostServiceImpl.getExploreFeed

    @Mock PostRepository postRepository;
    @Mock UserRepository userRepository;
    @Mock LikeRepository likeRepository;
    @Mock ImageService imageService;
    @Mock ImageCleanupService imageCleanupService;
    @Mock ApplicationEventPublisher eventPublisher;
    @Mock AiRecommendationClient aiRecommendationClient;

    final PlatformTransactionManager ptm = mock(PlatformTransactionManager.class);
    @Spy TransactionTemplate transactionTemplate = new TransactionTemplate(ptm);

    @InjectMocks PostServiceImpl service;

    private static Post post(String id, User author) {
        return Post.builder().id(id).user(author).content("c-" + id).build();
    }

    private final User me = User.builder().id("u-me").username("me").displayName("Me").build();
    private final User other = User.builder().id("u-other").username("other").displayName("Other").build();

    @Test
    void aiFails_fallsBackToRecentPopular_excludingOwnPosts() {
        when(userRepository.findByUsername("me")).thenReturn(Optional.of(me));
        when(aiRecommendationClient.fetchExploreIds("u-me", 10)).thenReturn(Optional.empty());
        when(postRepository.findRecentPopular(any(LocalDateTime.class), any(Pageable.class)))
                .thenReturn(List.of(post("mine", me), post("p1", other), post("p2", other)));

        List<PostResponse> result = service.getExploreFeed("me", 10);

        assertThat(result).extracting(PostResponse::getId).containsExactly("p1", "p2");
        ArgumentCaptor<LocalDateTime> since = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(postRepository).findRecentPopular(since.capture(), any(Pageable.class));
        assertThat(since.getValue()).isBefore(LocalDateTime.now().minusDays(6)).isAfter(LocalDateTime.now().minusDays(8));
    }

    @Test
    void aiReturnsEmptyList_alsoFallsBack() {
        when(userRepository.findByUsername("me")).thenReturn(Optional.of(me));
        when(aiRecommendationClient.fetchExploreIds("u-me", 10)).thenReturn(Optional.of(List.of()));
        when(postRepository.findRecentPopular(any(LocalDateTime.class), any(Pageable.class)))
                .thenReturn(List.of(post("p1", other)));

        assertThat(service.getExploreFeed("me", 10)).hasSize(1);
    }

    @Test
    void aiSucceeds_hydratesInRecommendedOrder_noFallback() {
        when(userRepository.findByUsername("me")).thenReturn(Optional.of(me));
        when(aiRecommendationClient.fetchExploreIds("u-me", 10)).thenReturn(Optional.of(List.of("p2", "p1")));
        when(postRepository.findActiveByIdIn(anyList())).thenReturn(List.of(post("p1", other), post("p2", other)));

        List<PostResponse> result = service.getExploreFeed("me", 10);

        assertThat(result).extracting(PostResponse::getId).containsExactly("p2", "p1");
        verify(postRepository, never()).findRecentPopular(any(), any());
    }

    @Test
    void aiCall_happensWithoutAnyOpenTransaction() {
        when(userRepository.findByUsername("me")).thenReturn(Optional.of(me));
        when(aiRecommendationClient.fetchExploreIds("u-me", 10)).thenReturn(Optional.of(List.of("p1")));
        when(postRepository.findActiveByIdIn(anyList())).thenReturn(List.of(post("p1", other)));

        service.getExploreFeed("me", 10);

        InOrder order = inOrder(aiRecommendationClient, ptm);
        order.verify(aiRecommendationClient).fetchExploreIds(any(), anyInt());
        order.verify(ptm).getTransaction(argThat(def -> def.isReadOnly()));
    }

    @Test
    void getExploreFeed_isNotMethodTransactional() throws Exception {
        var m = PostServiceImpl.class.getMethod("getExploreFeed", String.class, int.class);
        assertThat(m.getAnnotation(Transactional.class)).isNull();
    }

    @Test
    void createUpdateDelete_areNotMethodTransactional() throws Exception {
        assertThat(PostServiceImpl.class.getMethod("createPost", String.class, String.class, List.class)
                .getAnnotation(Transactional.class)).isNull();
        assertThat(PostServiceImpl.class.getMethod("updatePost", String.class, String.class, String.class, java.util.Set.class, List.class)
                .getAnnotation(Transactional.class)).isNull();
        assertThat(PostServiceImpl.class.getMethod("deletePost", String.class, String.class)
                .getAnnotation(Transactional.class)).isNull();
    }
}
