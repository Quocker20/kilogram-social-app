package com.kilogram.backendcore.service;

import com.kilogram.backendcore.entity.Notification.NotificationType;
import com.kilogram.backendcore.entity.Post;
import com.kilogram.backendcore.entity.User;
import com.kilogram.backendcore.entity.UserInteraction;
import com.kilogram.backendcore.event.NotificationRequestedEvent;
import com.kilogram.backendcore.exception.NotFoundException;
import com.kilogram.backendcore.repository.LikeRepository;
import com.kilogram.backendcore.repository.PostRepository;
import com.kilogram.backendcore.repository.UserInteractionRepository;
import com.kilogram.backendcore.repository.UserRepository;
import com.kilogram.backendcore.service.impl.LikeServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.ApplicationEventPublisher;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LikeServiceImplTest {

    @Mock LikeRepository likeRepository;
    @Mock PostRepository postRepository;
    @Mock UserRepository userRepository;
    @Mock UserInteractionRepository userInteractionRepository;
    @Mock ApplicationEventPublisher eventPublisher;
    @InjectMocks LikeServiceImpl service;

    private User alice;

    @BeforeEach
    void setUp() {
        alice = User.builder().id("u-alice").username("alice").build();
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(alice));
        when(postRepository.existsActiveById("p1")).thenReturn(true);
        when(postRepository.lockActiveById("p1")).thenReturn(Optional.of("p1"));
        when(postRepository.getReferenceById("p1")).thenReturn(Post.builder().id("p1").build());
        when(postRepository.findOwnerUsernameById("p1")).thenReturn(Optional.of("bob"));
    }

    @Test
    void likeTwice_incrementsOnceAndPublishesEventOnce() {
        when(likeRepository.insertIgnore("p1", "u-alice")).thenReturn(1, 0);

        service.likePost("alice", "p1");
        service.likePost("alice", "p1");

        verify(postRepository, times(1)).incrementLikeCount("p1");
        ArgumentCaptor<Object> ev = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher, times(1)).publishEvent(ev.capture());
        assertEquals(new NotificationRequestedEvent("alice", "bob", NotificationType.LIKE, "p1"), ev.getValue());
        verify(userInteractionRepository, times(1)).save(any(UserInteraction.class));
    }

    @Test
    void like_whenInsertIgnoreReturnsZero_isNoOp() {
        when(likeRepository.insertIgnore("p1", "u-alice")).thenReturn(0);

        assertDoesNotThrow(() -> service.likePost("alice", "p1"));

        verify(postRepository, never()).incrementLikeCount(any());
        verify(eventPublisher, never()).publishEvent(any(Object.class));
        verify(userInteractionRepository, never()).save(any());
    }

    @Test
    void like_postMissingOrAuthorInactive_throwsNotFoundAndTouchesNoLikeRow() {
        when(postRepository.lockActiveById("ghost")).thenReturn(Optional.empty());

        assertThrows(NotFoundException.class, () -> service.likePost("alice", "ghost"));

        verifyNoInteractions(likeRepository);
        verify(postRepository, never()).incrementLikeCount(any());
    }

    @Test
    void unlike_whenNotLiked_isNoOp() {
        when(likeRepository.deleteLike("p1", "u-alice")).thenReturn(0);

        assertDoesNotThrow(() -> service.unlikePost("alice", "p1"));

        verify(postRepository, never()).decrementLikeCount(any());
        verify(userInteractionRepository, never()).save(any());
    }

    @Test
    void unlike_whenDeleted_decrementsOnceAndLogsUnlike() {
        when(likeRepository.deleteLike("p1", "u-alice")).thenReturn(1);

        service.unlikePost("alice", "p1");

        verify(postRepository, times(1)).decrementLikeCount("p1");
        ArgumentCaptor<UserInteraction> cap = ArgumentCaptor.forClass(UserInteraction.class);
        verify(userInteractionRepository).save(cap.capture());
        assertEquals(UserInteraction.InteractionType.UNLIKE, cap.getValue().getInteractionType());
    }

    @Test
    void unlike_postMissing_throwsNotFound() {
        when(postRepository.lockActiveById("ghost")).thenReturn(Optional.empty());

        assertThrows(NotFoundException.class, () -> service.unlikePost("alice", "ghost"));

        verify(likeRepository, never()).deleteLike(any(), any());
    }

    @Test
    void like_locksPostRowBeforeInsertingLike() {
        when(likeRepository.insertIgnore("p1", "u-alice")).thenReturn(1);

        service.likePost("alice", "p1");

        InOrder order = inOrder(postRepository, likeRepository);
        order.verify(postRepository).lockActiveById("p1");
        order.verify(likeRepository).insertIgnore("p1", "u-alice");
        order.verify(postRepository).incrementLikeCount("p1");
    }

    @Test
    void unlike_locksPostRowBeforeDeletingLike() {
        when(likeRepository.deleteLike("p1", "u-alice")).thenReturn(1);

        service.unlikePost("alice", "p1");

        InOrder order = inOrder(postRepository, likeRepository);
        order.verify(postRepository).lockActiveById("p1");
        order.verify(likeRepository).deleteLike("p1", "u-alice");
        order.verify(postRepository).decrementLikeCount("p1");
    }

    @Test
    void unlike_postMissing_neverTouchesLikeRows() {
        when(postRepository.lockActiveById("ghost")).thenReturn(Optional.empty());

        assertThrows(NotFoundException.class, () -> service.unlikePost("alice", "ghost"));

        verifyNoInteractions(likeRepository);
        verify(postRepository, never()).decrementLikeCount(any());
    }

    @Test
    void getPostLikers_postMissing_throwsNotFound() {
        when(postRepository.existsActiveById("ghost")).thenReturn(false);
        when(postRepository.existsById("ghost")).thenReturn(false);

        assertThrows(NotFoundException.class, () -> service.getPostLikers("ghost", 0, 10));
    }

    @Test
    void like_unknownUser_throwsNotFound() {
        when(userRepository.findByUsername("nobody")).thenReturn(Optional.empty());

        assertThrows(NotFoundException.class, () -> service.likePost("nobody", "p1"));
    }
}
