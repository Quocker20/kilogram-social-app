package com.kilogram.backendcore.controller;

import com.kilogram.backendcore.exception.GlobalExceptionHandler;
import com.kilogram.backendcore.service.ChatService;
import com.kilogram.backendcore.service.CommentService;
import com.kilogram.backendcore.service.LikeService;
import com.kilogram.backendcore.service.NotificationService;
import com.kilogram.backendcore.service.PostService;
import com.kilogram.backendcore.service.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** WP-B (C4): page/size/limit/ids/q caps are enforced by built-in method validation (no class-level @Validated). */
class PaginationValidationTest {

    record Ep(String name, String path, int defPage, int defSize) {
        @Override public String toString() { return name; }
    }

    static Stream<Ep> paged() {
        return Stream.of(
                new Ep("posts-by-user", "/api/posts/users/bob", 0, 10),
                new Ep("feed", "/api/posts/feed", 0, 10),
                new Ep("followers", "/api/users/bob/followers", 0, 20),
                new Ep("following", "/api/users/bob/following", 0, 20),
                new Ep("likers", "/api/posts/p1/likes", 0, 20),
                new Ep("comments", "/api/posts/p1/comments", 0, 10),
                new Ep("notifications", "/api/notifications", 0, 20),
                new Ep("conversations", "/api/chat/conversations", 0, 15),
                new Ep("messages", "/api/chat/conversations/c1/messages", 0, 30));
    }

    PostService postService;
    UserService userService;
    LikeService likeService;
    CommentService commentService;
    NotificationService notificationService;
    ChatService chatService;
    MockMvc mvc;

    @BeforeEach
    void setUp() {
        postService = mock(PostService.class);
        userService = mock(UserService.class);
        likeService = mock(LikeService.class);
        commentService = mock(CommentService.class);
        notificationService = mock(NotificationService.class);
        chatService = mock(ChatService.class);
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mvc = MockMvcBuilders.standaloneSetup(
                        new PostController(postService), new UserController(userService),
                        new LikeController(likeService), new CommentController(commentService),
                        new NotificationController(notificationService), new ChatController(chatService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setValidator(validator)
                .build();
    }

    private void assertNoServiceCalls() {
        verifyNoInteractions(postService, userService, likeService, commentService, notificationService, chatService);
    }

    @ParameterizedTest @MethodSource("paged")
    void hugeSizeRejected(Ep ep) throws Exception {
        mvc.perform(get(ep.path()).param("size", "100000000").principal(() -> "alice"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.status").value(400));
        assertNoServiceCalls();
    }

    @ParameterizedTest @MethodSource("paged")
    void size51Rejected(Ep ep) throws Exception {
        mvc.perform(get(ep.path()).param("size", "51").principal(() -> "alice")).andExpect(status().isBadRequest());
        assertNoServiceCalls();
    }

    @ParameterizedTest @MethodSource("paged")
    void size0Rejected(Ep ep) throws Exception {
        mvc.perform(get(ep.path()).param("size", "0").principal(() -> "alice")).andExpect(status().isBadRequest());
        assertNoServiceCalls();
    }

    @ParameterizedTest @MethodSource("paged")
    void size50Accepted(Ep ep) throws Exception {
        mvc.perform(get(ep.path()).param("size", "50").principal(() -> "alice")).andExpect(status().isOk());
    }

    @ParameterizedTest @MethodSource("paged")
    void negativePageRejected(Ep ep) throws Exception {
        mvc.perform(get(ep.path()).param("page", "-1").principal(() -> "alice")).andExpect(status().isBadRequest());
        assertNoServiceCalls();
    }

    @ParameterizedTest @MethodSource("paged")
    void nonNumericSizeIs400Not500(Ep ep) throws Exception {
        mvc.perform(get(ep.path()).param("size", "abc").principal(() -> "alice")).andExpect(status().isBadRequest());
        assertNoServiceCalls();
    }

    @ParameterizedTest @MethodSource("paged")
    void defaultsPreserved(Ep ep) throws Exception {
        mvc.perform(get(ep.path()).principal(() -> "alice")).andExpect(status().isOk());
        switch (ep.name()) {
            case "posts-by-user" -> verify(postService).getUserPosts("alice", "bob", ep.defPage(), ep.defSize());
            case "feed" -> verify(postService).getNewsFeed("alice", ep.defPage(), ep.defSize());
            case "followers" -> verify(userService).getFollowers("bob", ep.defPage(), ep.defSize());
            case "following" -> verify(userService).getFollowing("bob", ep.defPage(), ep.defSize());
            case "likers" -> verify(likeService).getPostLikers("p1", ep.defPage(), ep.defSize());
            case "comments" -> verify(commentService).getPostComments("p1", ep.defPage(), ep.defSize());
            case "notifications" -> verify(notificationService).getNotifications("alice", ep.defPage(), ep.defSize());
            case "conversations" -> verify(chatService).getUserConversations(eq("alice"),
                    argThat(p -> p.getPageNumber() == 0 && p.getPageSize() == 15));
            case "messages" -> verify(chatService).getConversationMessages(eq("c1"), eq("alice"),
                    argThat(p -> p.getPageNumber() == 0 && p.getPageSize() == 30));
            default -> throw new IllegalStateException(ep.name());
        }
    }

    @Test
    void exploreLimit51Rejected() throws Exception {
        mvc.perform(get("/api/posts/explore").param("limit", "51").principal(() -> "alice"))
                .andExpect(status().isBadRequest());
        verify(postService, never()).getExploreFeed(anyString(), anyInt());
    }

    @Test
    void exploreLimit0Rejected() throws Exception {
        mvc.perform(get("/api/posts/explore").param("limit", "0").principal(() -> "alice"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void exploreLimit50AndDefault() throws Exception {
        mvc.perform(get("/api/posts/explore").param("limit", "50").principal(() -> "alice")).andExpect(status().isOk());
        verify(postService).getExploreFeed("alice", 50);
        mvc.perform(get("/api/posts/explore").principal(() -> "alice")).andExpect(status().isOk());
        verify(postService).getExploreFeed("alice", 20);
    }

    private static String ids(int n) {
        return IntStream.range(0, n).mapToObj(i -> "\"id" + i + "\"").collect(Collectors.joining(",", "[", "]"));
    }

    @Test
    void recommended101IdsRejected() throws Exception {
        mvc.perform(post("/api/posts/explore/recommended").contentType(MediaType.APPLICATION_JSON).content(ids(101)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.status").value(400));
        verify(postService, never()).getRecommendedPosts(any());
    }

    @Test
    void recommended100IdsAccepted() throws Exception {
        mvc.perform(post("/api/posts/explore/recommended").contentType(MediaType.APPLICATION_JSON).content(ids(100)))
                .andExpect(status().isOk());
        verify(postService).getRecommendedPosts(any());
    }

    @Test
    void recommendedBlankIdRejected() throws Exception {
        mvc.perform(post("/api/posts/explore/recommended").contentType(MediaType.APPLICATION_JSON)
                        .content("[\"a\",\"\"]"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void searchQuery51CharsRejected() throws Exception {
        mvc.perform(get("/api/users/search").param("q", "a".repeat(51))).andExpect(status().isBadRequest());
        verify(userService, never()).searchUsers(any());
    }

    @Test
    void searchQuery50CharsAndDefaultAccepted() throws Exception {
        mvc.perform(get("/api/users/search").param("q", "a".repeat(50))).andExpect(status().isOk());
        mvc.perform(get("/api/users/search")).andExpect(status().isOk());
        verify(userService).searchUsers("");
    }
}
