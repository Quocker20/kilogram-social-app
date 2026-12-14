package com.kilogram.backendcore.service;

import com.kilogram.backendcore.dto.request.CommentCreateRequest;
import com.kilogram.backendcore.dto.request.CommentUpdateRequest;
import com.kilogram.backendcore.entity.Comment;
import com.kilogram.backendcore.entity.Notification.NotificationType;
import com.kilogram.backendcore.entity.Post;
import com.kilogram.backendcore.entity.User;
import com.kilogram.backendcore.event.NotificationRequestedEvent;
import com.kilogram.backendcore.exception.ForbiddenException;
import com.kilogram.backendcore.exception.NotFoundException;
import com.kilogram.backendcore.repository.CommentRepository;
import com.kilogram.backendcore.repository.PostRepository;
import com.kilogram.backendcore.repository.UserInteractionRepository;
import com.kilogram.backendcore.repository.UserRepository;
import com.kilogram.backendcore.service.impl.CommentServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.ApplicationEventPublisher;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CommentServiceImplTest {

    @Mock CommentRepository commentRepository;
    @Mock PostRepository postRepository;
    @Mock UserRepository userRepository;
    @Mock UserInteractionRepository userInteractionRepository;
    @Mock ApplicationEventPublisher eventPublisher;
    @InjectMocks CommentServiceImpl service;

    private User alice;
    private User bob;
    private Comment bobsComment;

    @BeforeEach
    void setUp() {
        alice = User.builder().id("u-alice").username("alice").build();
        bob = User.builder().id("u-bob").username("bob").build();
        Post post = Post.builder().id("p1").user(bob).build();
        bobsComment = Comment.builder().id("c1").post(post).user(bob).content("hi").build();

        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(alice));
        when(postRepository.existsActiveById("p1")).thenReturn(true);
        when(postRepository.getReferenceById("p1")).thenReturn(post);
        when(postRepository.findOwnerUsernameById("p1")).thenReturn(Optional.of("bob"));
        when(commentRepository.save(any(Comment.class))).thenAnswer(i -> i.getArgument(0));
    }

    private CommentCreateRequest create(String content) {
        CommentCreateRequest r = new CommentCreateRequest();
        r.setContent(content);
        return r;
    }

    private CommentUpdateRequest update(String content) {
        CommentUpdateRequest r = new CommentUpdateRequest();
        r.setContent(content);
        return r;
    }

    @Test
    void createComment_publishesEventInsteadOfCallingNotificationService() {
        service.createComment("alice", "p1", create("nice"));

        ArgumentCaptor<Object> ev = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher, times(1)).publishEvent(ev.capture());
        assertEquals(new NotificationRequestedEvent("alice", "bob", NotificationType.COMMENT, "p1"), ev.getValue());
        verify(postRepository).incrementCommentCount("p1");
    }

    @Test
    void createComment_postInactiveOrMissing_throwsNotFound() {
        when(postRepository.existsActiveById("p1")).thenReturn(false);

        assertThrows(NotFoundException.class, () -> service.createComment("alice", "p1", create("x")));

        verify(commentRepository, never()).save(any());
        verify(postRepository, never()).incrementCommentCount(any());
        verify(eventPublisher, never()).publishEvent(any(Object.class));
    }

    @Test
    void deleteComment_byStranger_throwsForbidden() {
        when(commentRepository.findWithDetailsById("c1")).thenReturn(Optional.of(bobsComment));

        assertThrows(ForbiddenException.class, () -> service.deleteComment("alice", "c1"));

        verify(commentRepository, never()).delete(any());
    }

    @Test
    void deleteComment_missing_throwsNotFound() {
        when(commentRepository.findWithDetailsById("nope")).thenReturn(Optional.empty());

        assertThrows(NotFoundException.class, () -> service.deleteComment("alice", "nope"));
    }

    @Test
    void updateComment_byStranger_throwsForbidden() {
        when(commentRepository.findById("c1")).thenReturn(Optional.of(bobsComment));

        assertThrows(ForbiddenException.class, () -> service.updateComment("alice", "c1", update("edited")));

        verify(commentRepository, never()).save(any());
    }

    @Test
    void updateComment_missing_throwsNotFound() {
        when(commentRepository.findById("nope")).thenReturn(Optional.empty());

        assertThrows(NotFoundException.class, () -> service.updateComment("alice", "nope", update("x")));
    }

    @Test
    void getPostComments_postInactiveOrMissing_throwsNotFound() {
        when(postRepository.existsActiveById("ghost")).thenReturn(false);
        when(postRepository.existsById("ghost")).thenReturn(false);

        assertThrows(NotFoundException.class, () -> service.getPostComments("ghost", 0, 10));
    }
}
