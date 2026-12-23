package com.kilogram.backendcore.service;

import com.kilogram.backendcore.dto.response.NotificationResponse;
import com.kilogram.backendcore.entity.Notification;
import com.kilogram.backendcore.entity.Notification.NotificationType;
import com.kilogram.backendcore.entity.Post;
import com.kilogram.backendcore.entity.User;
import com.kilogram.backendcore.repository.FollowRepository;
import com.kilogram.backendcore.repository.NotificationRepository;
import com.kilogram.backendcore.repository.PostImageRepository;
import com.kilogram.backendcore.repository.PostRepository;
import com.kilogram.backendcore.repository.UserRepository;
import com.kilogram.backendcore.service.impl.NotificationBatchWriter;
import com.kilogram.backendcore.service.impl.NotificationBatchWriter.FanoutContext;
import com.kilogram.backendcore.service.impl.NotificationBatchWriter.PushItem;
import com.kilogram.backendcore.service.impl.NotificationServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.SliceImpl;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class NotificationFanoutTest {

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

    @AfterEach
    void clearSync() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    private User user(String id, String username) {
        return User.builder().id(id).username(username).displayName(username.toUpperCase())
                .avatarUrl("http://img/" + username).build();
    }

    /** Serves keyset pages of `total` ids (u0000..), honouring afterId and page size. */
    private void stubFollowers(int total) {
        List<String> all = new ArrayList<>();
        for (int i = 0; i < total; i++) all.add(String.format("u%04d", i));
        when(followRepository.findActiveFollowerIdsByFollowingId(eq("author-id"), anyString(), any(Pageable.class)))
                .thenAnswer(inv -> {
                    String after = inv.getArgument(1);
                    Pageable p = inv.getArgument(2);
                    List<String> rest = all.stream().filter(id -> id.compareTo(after) > 0).toList();
                    List<String> page = rest.stream().limit(p.getPageSize()).toList();
                    return new SliceImpl<>(page, p, rest.size() > page.size());
                });
    }

    private void stubAuthor() {
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user("author-id", "alice")));
        when(postImageRepository.findImageUrlsByPostId(eq("post-1"), any(Pageable.class)))
                .thenReturn(List.of("http://thumb/1.jpg"));
    }

    // ---- fan-out chunking ----

    @Test
    void fanout_1200Followers_writesThreeChunks_500_500_200() {
        stubAuthor();
        stubFollowers(1200);
        List<Integer> sizes = new ArrayList<>();
        when(batchWriter.writeChunk(any(FanoutContext.class), anyList())).thenAnswer(inv -> {
            sizes.add(((List<?>) inv.getArgument(1)).size());
            return List.of();
        });

        service.notifyFollowers("alice", "post-1");

        assertEquals(List.of(500, 500, 200), sizes);
        verify(notificationRepository, never()).save(any());
    }

    @Test
    void fanout_contextIsComputedOnce() {
        stubAuthor();
        stubFollowers(1200);
        when(batchWriter.writeChunk(any(), anyList())).thenReturn(List.of());

        service.notifyFollowers("alice", "post-1");

        verify(userRepository, times(1)).findByUsername("alice");
        verify(postImageRepository, times(1)).findImageUrlsByPostId(eq("post-1"), any(Pageable.class));
        ArgumentCaptor<FanoutContext> ctx = ArgumentCaptor.forClass(FanoutContext.class);
        verify(batchWriter, times(3)).writeChunk(ctx.capture(), anyList());
        FanoutContext c = ctx.getAllValues().get(0);
        assertEquals("author-id", c.actorId());
        assertEquals("alice", c.actorUsername());
        assertEquals("ALICE", c.actorDisplayName());
        assertEquals("post-1", c.postId());
        assertEquals("http://thumb/1.jpg", c.thumbnailUrl());
    }

    @Test
    void fanout_chunkTwoFails_chunkThreeStillRuns_noExceptionPropagates() {
        stubAuthor();
        stubFollowers(1200);
        AtomicInteger calls = new AtomicInteger();
        when(batchWriter.writeChunk(any(), anyList())).thenAnswer(inv -> {
            if (calls.incrementAndGet() == 2) throw new IllegalStateException("db down for chunk 2");
            return List.of();
        });

        assertDoesNotThrow(() -> service.notifyFollowers("alice", "post-1"));

        assertEquals(3, calls.get());
    }

    @Test
    void fanout_pushesEachWrittenNotificationAfterItsChunk() {
        stubAuthor();
        stubFollowers(3);
        NotificationResponse payload = NotificationResponse.builder().id("n1").type("NEW_POST").build();
        when(batchWriter.writeChunk(any(), anyList()))
                .thenReturn(List.of(new PushItem("bob", payload), new PushItem("carol", payload)));

        service.notifyFollowers("alice", "post-1");

        verify(messagingTemplate).convertAndSendToUser("bob", "/topic/notifications", payload);
        verify(messagingTemplate).convertAndSendToUser("carol", "/topic/notifications", payload);
    }

    @Test
    void fanout_failedChunkIsNotPushed() {
        stubAuthor();
        stubFollowers(3);
        when(batchWriter.writeChunk(any(), anyList())).thenThrow(new RuntimeException("boom"));

        service.notifyFollowers("alice", "post-1");

        verifyNoInteractions(messagingTemplate);
    }

    @Test
    void fanout_unknownAuthor_doesNothing() {
        when(userRepository.findByUsername("ghost")).thenReturn(Optional.empty());

        assertDoesNotThrow(() -> service.notifyFollowers("ghost", "post-1"));

        verifyNoInteractions(batchWriter);
        verifyNoInteractions(followRepository);
    }

    @Test
    void fanout_noFollowers_noChunks() {
        stubAuthor();
        stubFollowers(0);

        service.notifyFollowers("alice", "post-1");

        verify(batchWriter, never()).writeChunk(any(), anyList());
    }

    @Test
    void fanout_followerQueryFailure_stopsWithoutLooping() {
        stubAuthor();
        when(followRepository.findActiveFollowerIdsByFollowingId(anyString(), anyString(), any(Pageable.class)))
                .thenThrow(new RuntimeException("db down"));

        assertDoesNotThrow(() -> service.notifyFollowers("alice", "post-1"));

        verify(followRepository, times(1))
                .findActiveFollowerIdsByFollowingId(anyString(), anyString(), any(Pageable.class));
    }

    // ---- annotations (reflection) ----

    @Test
    void notifyFollowers_isNotTransactional() throws Exception {
        Method m = NotificationServiceImpl.class.getMethod("notifyFollowers", String.class, String.class);
        assertNull(m.getAnnotation(Transactional.class));
        assertNull(NotificationServiceImpl.class.getAnnotation(Transactional.class));
    }

    @Test
    void writeChunk_isRequiresNew() throws Exception {
        Method m = NotificationBatchWriter.class.getMethod("writeChunk", FanoutContext.class, List.class);
        Transactional tx = m.getAnnotation(Transactional.class);
        assertNotNull(tx);
        assertEquals(Propagation.REQUIRES_NEW, tx.propagation());
    }

    @Test
    void createAndSend_isTransactional() throws Exception {
        Method m = NotificationServiceImpl.class.getMethod("createAndSend",
                String.class, String.class, NotificationType.class, String.class);
        assertNotNull(m.getAnnotation(Transactional.class));
    }

    // ---- createAndSend: push only after commit ----

    private void stubSingle() {
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user("a-id", "alice")));
        when(userRepository.findByUsername("bob")).thenReturn(Optional.of(user("b-id", "bob")));
        when(postRepository.getReferenceById("post-1")).thenReturn(Post.builder().id("post-1").build());
        when(postImageRepository.findImageUrlsByPostId(eq("post-1"), any(Pageable.class)))
                .thenReturn(List.of("http://thumb/1.jpg"));
        when(notificationRepository.save(any())).thenAnswer(inv -> {
            Notification n = inv.getArgument(0);
            n.setId("n-1");
            return n;
        });
    }

    @Test
    void createAndSend_pushesOnlyAfterCommit() {
        stubSingle();
        TransactionSynchronizationManager.initSynchronization();

        service.createAndSend("alice", "bob", NotificationType.LIKE, "post-1");

        verify(notificationRepository).save(any());
        verifyNoInteractions(messagingTemplate);

        List<TransactionSynchronization> syncs = TransactionSynchronizationManager.getSynchronizations();
        assertEquals(1, syncs.size());
        syncs.forEach(TransactionSynchronization::afterCommit);

        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(messagingTemplate, times(1))
                .convertAndSendToUser(eq("bob"), eq("/topic/notifications"), payload.capture());
        NotificationResponse r = (NotificationResponse) payload.getValue();
        assertEquals("n-1", r.getId());
        assertEquals("LIKE", r.getType());
        assertEquals("post-1", r.getPostId());
        assertEquals("http://thumb/1.jpg", r.getPostThumbnailUrl());
        assertEquals("ALICE liked your post", r.getMessage());
    }

    @Test
    void createAndSend_rolledBack_neverPushes() {
        stubSingle();
        TransactionSynchronizationManager.initSynchronization();

        service.createAndSend("alice", "bob", NotificationType.COMMENT, "post-1");
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        verifyNoInteractions(messagingTemplate);
    }

    @Test
    void createAndSend_usesReferenceForPost_notFindById() {
        stubSingle();
        TransactionSynchronizationManager.initSynchronization();

        service.createAndSend("alice", "bob", NotificationType.LIKE, "post-1");

        verify(postRepository).getReferenceById("post-1");
        verify(postRepository, never()).findById(any());
    }

    @Test
    void createAndSend_selfNotification_savesNothing() {
        service.createAndSend("alice", "alice", NotificationType.LIKE, "post-1");

        verifyNoInteractions(notificationRepository);
        verifyNoInteractions(messagingTemplate);
    }

    @Test
    void createAndSend_unknownRecipient_savesNothing() {
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user("a-id", "alice")));
        when(userRepository.findByUsername("nobody")).thenReturn(Optional.empty());

        service.createAndSend("alice", "nobody", NotificationType.LIKE, "post-1");

        verify(notificationRepository, never()).save(any());
    }
}
