package com.kilogram.backendcore.service;

import com.kilogram.backendcore.dto.response.NotificationResponse;
import com.kilogram.backendcore.entity.Notification;
import com.kilogram.backendcore.entity.Notification.NotificationType;
import com.kilogram.backendcore.entity.Post;
import com.kilogram.backendcore.entity.User;
import com.kilogram.backendcore.repository.NotificationRepository;
import com.kilogram.backendcore.repository.PostRepository;
import com.kilogram.backendcore.repository.UserRepository;
import com.kilogram.backendcore.service.impl.NotificationBatchWriter;
import com.kilogram.backendcore.service.impl.NotificationBatchWriter.FanoutContext;
import com.kilogram.backendcore.service.impl.NotificationBatchWriter.PushItem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class NotificationBatchWriterTest {

    @Mock NotificationRepository notificationRepository;
    @Mock UserRepository userRepository;
    @Mock PostRepository postRepository;

    private final FanoutContext ctx =
            new FanoutContext("a-id", "alice", "Alice", "http://av", "post-1", "http://thumb");

    @Test
    @SuppressWarnings("unchecked")
    void writeChunk_savesOneBatch_usesReferencesAndOneUserQuery() {
        User bob = User.builder().id("b").username("bob").build();
        User carol = User.builder().id("c").username("carol").build();
        when(userRepository.findAllById(anyList())).thenReturn(List.of(bob, carol));
        User actorRef = User.builder().id("a-id").build();
        Post postRef = Post.builder().id("post-1").build();
        when(userRepository.getReferenceById("a-id")).thenReturn(actorRef);
        when(postRepository.getReferenceById("post-1")).thenReturn(postRef);
        when(notificationRepository.saveAll(anyList())).thenAnswer(inv -> {
            List<Notification> l = inv.getArgument(0);
            int i = 0;
            for (Notification n : l) n.setId("n" + i++);
            return l;
        });

        List<PushItem> out = new NotificationBatchWriter(notificationRepository, userRepository, postRepository)
                .writeChunk(ctx, List.of("b", "c"));

        ArgumentCaptor<List<Notification>> saved = ArgumentCaptor.forClass(List.class);
        verify(notificationRepository, times(1)).saveAll(saved.capture());
        assertEquals(2, saved.getValue().size());
        Notification n0 = saved.getValue().get(0);
        assertSame(actorRef, n0.getActor());
        assertSame(postRef, n0.getPost());
        assertEquals(NotificationType.NEW_POST, n0.getType());
        verify(userRepository, times(1)).findAllById(anyList());
        verify(userRepository, never()).findByUsername(any());
        verify(postRepository, never()).findById(any());

        assertEquals(List.of("bob", "carol"), out.stream().map(PushItem::recipientUsername).toList());
        NotificationResponse p = out.get(0).payload();
        assertEquals("NEW_POST", p.getType());
        assertEquals("alice", p.getActorUsername());
        assertEquals("Alice", p.getActorDisplayName());
        assertEquals("http://av", p.getActorAvatarUrl());
        assertEquals("Alice posted a new post", p.getMessage());
        assertEquals("post-1", p.getPostId());
        assertEquals("http://thumb", p.getPostThumbnailUrl());
        assertEquals("n0", p.getId());
        assertFalse(p.isRead());
        assertNotNull(p.getCreatedAt());
    }
}
