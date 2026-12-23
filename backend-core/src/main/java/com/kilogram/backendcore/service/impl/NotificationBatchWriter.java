package com.kilogram.backendcore.service.impl;

import com.kilogram.backendcore.dto.response.NotificationResponse;
import com.kilogram.backendcore.entity.Notification;
import com.kilogram.backendcore.entity.Notification.NotificationType;
import com.kilogram.backendcore.entity.Post;
import com.kilogram.backendcore.entity.User;
import com.kilogram.backendcore.repository.NotificationRepository;
import com.kilogram.backendcore.repository.PostRepository;
import com.kilogram.backendcore.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Writes one chunk of NEW_POST notifications in its own transaction.
 *
 * <p>Deliberately a separate bean: {@code @Transactional(REQUIRES_NEW)} only works when called through
 * the Spring proxy, so the fan-out loop in {@link NotificationServiceImpl} must not call it on itself.
 * A failing chunk rolls back alone and does not affect the other chunks.</p>
 */
@Component
@RequiredArgsConstructor
public class NotificationBatchWriter {

    /** Everything about the author / post that is identical for all recipients (computed once). */
    public record FanoutContext(String actorId, String actorUsername, String actorDisplayName,
                                String actorAvatarUrl, String postId, String thumbnailUrl) {}

    /** A committed notification ready to be pushed over WebSocket. */
    public record PushItem(String recipientUsername, NotificationResponse payload) {}

    private final NotificationRepository notificationRepository;
    private final UserRepository userRepository;
    private final PostRepository postRepository;

    /**
     * Persists NEW_POST notifications for the given recipients (1 recipient query + 1 batched save).
     *
     * @return payloads to push after this transaction has committed
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public List<PushItem> writeChunk(FanoutContext ctx, List<String> recipientIds) {
        User actorRef = userRepository.getReferenceById(ctx.actorId());
        Post postRef = postRepository.getReferenceById(ctx.postId());
        List<User> recipients = userRepository.findAllById(recipientIds);

        List<Notification> notifications = new ArrayList<>(recipients.size());
        for (User recipient : recipients) {
            notifications.add(Notification.builder()
                    .actor(actorRef)
                    .recipient(recipient)
                    .type(NotificationType.NEW_POST)
                    .post(postRef)
                    .build());
        }
        List<Notification> saved = notificationRepository.saveAll(notifications);

        List<PushItem> pushes = new ArrayList<>(saved.size());
        for (int i = 0; i < saved.size(); i++) {
            Notification n = saved.get(i);
            pushes.add(new PushItem(recipients.get(i).getUsername(), NotificationResponse.builder()
                    .id(n.getId())
                    .type(NotificationType.NEW_POST.name())
                    .actorUsername(ctx.actorUsername())
                    .actorDisplayName(ctx.actorDisplayName())
                    .actorAvatarUrl(ctx.actorAvatarUrl())
                    .message(buildMessage(NotificationType.NEW_POST, ctx.actorDisplayName()))
                    .postId(ctx.postId())
                    .postThumbnailUrl(ctx.thumbnailUrl())
                    .isRead(false)
                    .createdAt(n.getCreatedAt() != null ? n.getCreatedAt() : LocalDateTime.now())
                    .build()));
        }
        return pushes;
    }

    static String buildMessage(NotificationType type, String actorDisplayName) {
        return switch (type) {
            case NEW_POST -> actorDisplayName + " posted a new post";
            case LIKE     -> actorDisplayName + " liked your post";
            case COMMENT  -> actorDisplayName + " commented on your post";
        };
    }
}
