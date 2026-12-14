package com.kilogram.backendcore.service;

import com.kilogram.backendcore.dto.response.NotificationResponse;
import com.kilogram.backendcore.entity.Notification;
import com.kilogram.backendcore.entity.Notification.NotificationType;
import com.kilogram.backendcore.entity.Post;
import com.kilogram.backendcore.entity.User;
import com.kilogram.backendcore.repository.FollowRepository;
import com.kilogram.backendcore.repository.NotificationRepository;
import com.kilogram.backendcore.repository.PostImageRepository;
import com.kilogram.backendcore.repository.PostImageRepository.PostThumbnail;
import com.kilogram.backendcore.repository.PostRepository;
import com.kilogram.backendcore.repository.UserRepository;
import com.kilogram.backendcore.service.impl.NotificationBatchWriter;
import com.kilogram.backendcore.service.impl.NotificationServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.SliceImpl;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * P2: a Slice query must not fetch-join a collection (Hibernate would paginate in memory).
 * The thumbnails are resolved with ONE batched query for the whole page instead.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class NotificationPagingTest {

    @Mock NotificationRepository notificationRepository;
    @Mock UserRepository userRepository;
    @Mock PostRepository postRepository;
    @Mock PostImageRepository postImageRepository;
    @Mock FollowRepository followRepository;
    @Mock SimpMessagingTemplate messagingTemplate;
    @Mock NotificationBatchWriter batchWriter;

    NotificationServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new NotificationServiceImpl(notificationRepository, userRepository, postRepository,
                postImageRepository, followRepository, messagingTemplate, batchWriter);
    }

    @Test
    void entityGraphDoesNotFetchCollections() throws Exception {
        Method m = NotificationRepository.class.getMethod("findByRecipientUsernameOrderByCreatedAtDesc",
                String.class, Pageable.class);
        EntityGraph graph = m.getAnnotation(EntityGraph.class);
        assertNotNull(graph);
        List<String> paths = Arrays.asList(graph.attributePaths());
        assertFalse(paths.contains("post.images"), paths.toString());
        assertTrue(paths.contains("actor"), paths.toString());
        assertTrue(paths.contains("post"), paths.toString());
    }

    private Notification notification(String id, User actor, Post post) {
        return Notification.builder().id(id).type(NotificationType.LIKE).actor(actor).post(post).build();
    }

    @Test
    void thumbnailsForTheWholePageComeFromOneBatchedQuery() {
        User actor = User.builder().id("a").username("bob").displayName("Bob").build();
        // Mocked posts: touching post.getImages() would be the lazy N+1 path; it must never happen.
        Post p1 = mock(Post.class);
        Post p2 = mock(Post.class);
        when(p1.getId()).thenReturn("p1");
        when(p2.getId()).thenReturn("p2");
        Slice<Notification> page = new SliceImpl<>(List.of(
                notification("n1", actor, p1),
                notification("n2", actor, p1),
                notification("n3", actor, p2),
                notification("n4", actor, null)));
        when(notificationRepository.findByRecipientUsernameOrderByCreatedAtDesc(anyString(), any(Pageable.class)))
                .thenReturn(page);
        when(postImageRepository.findThumbnailsByPostIds(anyCollection()))
                .thenReturn(List.of(new PostThumbnail("p1", "http://img/p1"), new PostThumbnail("p2", "http://img/p2")));

        List<NotificationResponse> out = service.getNotifications("alice", 0, 20).getContent();

        assertEquals(4, out.size());
        assertEquals("http://img/p1", out.get(0).getPostThumbnailUrl());
        assertEquals("http://img/p1", out.get(1).getPostThumbnailUrl());
        assertEquals("http://img/p2", out.get(2).getPostThumbnailUrl());
        assertNull(out.get(3).getPostThumbnailUrl());
        assertNull(out.get(3).getPostId());
        assertEquals("p1", out.get(0).getPostId());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<String>> ids = ArgumentCaptor.forClass(Collection.class);
        verify(postImageRepository, times(1)).findThumbnailsByPostIds(ids.capture());
        assertEquals(2, ids.getValue().size()); // distinct post ids only
        assertTrue(ids.getValue().containsAll(List.of("p1", "p2")));
        verify(p1, never()).getImages();
        verify(p2, never()).getImages();
        verifyNoMoreInteractions(postImageRepository);
    }

    @Test
    void pageWithoutPostsSkipsTheThumbnailQuery() {
        User actor = User.builder().id("a").username("bob").displayName("Bob").build();
        Slice<Notification> page = new SliceImpl<>(List.of(notification("n1", actor, null)));
        when(notificationRepository.findByRecipientUsernameOrderByCreatedAtDesc(anyString(), any(Pageable.class)))
                .thenReturn(page);

        service.getNotifications("alice", 0, 20);

        verify(postImageRepository, never()).findThumbnailsByPostIds(anyCollection());
    }
}
