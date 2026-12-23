package com.kilogram.backendcore.service;

import com.kilogram.backendcore.dto.chat.ChatSendRequestDto;
import com.kilogram.backendcore.dto.request.CommentCreateRequest;
import com.kilogram.backendcore.entity.Post;
import com.kilogram.backendcore.entity.User;
import com.kilogram.backendcore.repository.PostRepository;
import com.kilogram.backendcore.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Real-race integration test for WP-D (H2): idempotent like/unlike/follow with exact counters.
 *
 * Gated by IT_MYSQL=true. Needs a MySQL database that already has the schema (v4 + v5 SQL loaded), by default
 * {@code jdbc:mysql://localhost:3306/kilogram_test}; override with IT_MYSQL_URL. Credentials come from
 * DB_USERNAME / DB_PASSWORD. Redis is not required (the follow cache eviction is best-effort).
 * WARNING: the test wipes the tables it touches - use a dedicated database, never kilogram_db.
 */
@EnabledIfEnvironmentVariable(named = "IT_MYSQL", matches = "true")
@ActiveProfiles("test")
@SpringBootTest
class LikeFollowConcurrencyIT {

    private static final int THREADS = 8;

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        String url = System.getenv().getOrDefault("IT_MYSQL_URL",
                "jdbc:mysql://localhost:3306/kilogram_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC");
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> System.getenv().getOrDefault("DB_USERNAME", "root"));
        registry.add("spring.datasource.password", () -> System.getenv().getOrDefault("DB_PASSWORD", ""));
    }

    @Autowired LikeService likeService;
    @Autowired UserService userService;
    @Autowired UserRepository userRepository;
    @Autowired PostRepository postRepository;
    @Autowired CommentService commentService;
    @Autowired ChatService chatService;
    @Autowired JdbcTemplate jdbc;

    private User author;
    private User fan;
    private Post post;

    @BeforeEach
    void seed() {
        wipe();
        author = saveUser("it_author");
        fan = saveUser("it_fan");
        post = postRepository.save(Post.builder().user(author).content("race me").build());
    }

    @AfterEach
    void wipe() {
        for (String t : List.of("messages", "conversations", "notifications", "user_interactions", "likes", "comments", "follows")) {
            try {
                jdbc.update("DELETE FROM " + t);
            } catch (Exception ignored) {
                // table may not exist in a trimmed test schema
            }
        }
        jdbc.update("DELETE FROM post_images");
        jdbc.update("DELETE FROM posts");
        jdbc.update("DELETE FROM users WHERE username LIKE 'it\\_%'");
    }

    private User saveUser(String username) {
        return userRepository.save(User.builder()
                .username(username).password("x").displayName(username).dob(LocalDate.of(2000, 1, 1)).build());
    }

    private void runConcurrently(Runnable action) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        CountDownLatch ready = new CountDownLatch(THREADS);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Object>> futures = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            Callable<Object> task = () -> {
                ready.countDown();
                go.await();
                action.run();
                return null;
            };
            futures.add(pool.submit(task));
        }
        ready.await();
        go.countDown();
        for (Future<Object> f : futures) {
            f.get(30, TimeUnit.SECONDS); // any exception (e.g. duplicate key -> 500) fails the test
        }
        pool.shutdown();
    }

    private int likeCount() {
        return jdbc.queryForObject("SELECT like_count FROM posts WHERE id = ?", Integer.class, post.getId());
    }

    private int likeRows() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM likes WHERE post_id = ?", Integer.class, post.getId());
    }

    @Test
    void concurrentLike_yieldsOneRowAndCountOne() throws Exception {
        runConcurrently(() -> likeService.likePost("it_fan", post.getId()));

        assertEquals(1, likeRows());
        assertEquals(1, likeCount());
    }

    @Test
    void concurrentUnlike_decrementsExactlyOnce() throws Exception {
        likeService.likePost("it_fan", post.getId());
        assertEquals(1, likeCount());

        runConcurrently(() -> likeService.unlikePost("it_fan", post.getId()));

        assertEquals(0, likeRows());
        assertEquals(0, likeCount());
    }

    @Test
    void concurrentFollowToggle_firstWinnerOnly_countersConsistentWithRows() throws Exception {
        // Concurrent toggles may end either way, but counters must always equal the real row count (0 or 1).
        runConcurrently(() -> userService.toggleFollow("it_fan", "it_author"));

        int rows = jdbc.queryForObject("SELECT COUNT(*) FROM follows WHERE follower_id = ? AND following_id = ?",
                Integer.class, fan.getId(), author.getId());
        int followers = jdbc.queryForObject("SELECT num_of_followers FROM users WHERE id = ?", Integer.class, author.getId());
        int following = jdbc.queryForObject("SELECT num_of_following FROM users WHERE id = ?", Integer.class, fan.getId());
        assertEquals(rows, followers);
        assertEquals(rows, following);
    }

    @Test
    void followFromNothing_twoThreadsRacingInsert_countOne() throws Exception {
        // Both threads see "not following" -> exactly one insert wins, the other is a no-op that still reports true.
        // (With an even number of toggles a later toggle may unfollow, so use two racing threads only.)
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Boolean>> futures = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                go.await();
                return userService.toggleFollow("it_fan", "it_author");
            }));
        }
        ready.await();
        go.countDown();
        for (Future<Boolean> f : futures) {
            f.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();

        int rows = jdbc.queryForObject("SELECT COUNT(*) FROM follows WHERE follower_id = ?", Integer.class, fan.getId());
        int followers = jdbc.queryForObject("SELECT num_of_followers FROM users WHERE id = ?", Integer.class, author.getId());
        assertEquals(rows, followers);
    }

    @Test
    void concurrentComments_onSamePost_noDeadlock_countExact() throws Exception {
        CommentCreateRequest request = new CommentCreateRequest();
        request.setContent("hi");

        runConcurrently(() -> commentService.createComment("it_fan", post.getId(), request));

        assertEquals(THREADS, jdbc.queryForObject("SELECT comment_count FROM posts WHERE id = ?", Integer.class, post.getId()));
    }

    @Test
    void concurrentMessages_inSameConversation_noDeadlock() throws Exception {
        ChatSendRequestDto request = new ChatSendRequestDto();
        request.setReceiverId(author.getId());
        request.setContent("hello");
        chatService.sendMessage("it_fan", request); // create the conversation first

        runConcurrently(() -> chatService.sendMessage("it_fan", request));

        assertEquals(THREADS + 1, jdbc.queryForObject("SELECT COUNT(*) FROM messages", Integer.class));
    }

    @Test
    void savingStaleEntity_doesNotOverwriteCountersOrTokenVersion() {
        User stale = userRepository.findByUsername("it_author").orElseThrow();
        Post stalePost = postRepository.findById(post.getId()).orElseThrow();
        userService.toggleFollow("it_fan", "it_author");
        likeService.likePost("it_fan", post.getId());
        jdbc.update("UPDATE users SET token_version = 7 WHERE id = ?", stale.getId());

        stale.setBio("edited");
        userRepository.save(stale);
        stalePost.setContent("edited");
        postRepository.save(stalePost);

        assertEquals(1, jdbc.queryForObject("SELECT num_of_followers FROM users WHERE id = ?", Integer.class, stale.getId()));
        assertEquals(7, jdbc.queryForObject("SELECT token_version FROM users WHERE id = ?", Integer.class, stale.getId()));
        assertEquals(1, likeCount());
    }
}
