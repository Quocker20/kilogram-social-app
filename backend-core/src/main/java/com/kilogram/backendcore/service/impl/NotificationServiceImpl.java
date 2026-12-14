package com.kilogram.backendcore.service.impl;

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
import com.kilogram.backendcore.service.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
@RequiredArgsConstructor
@Slf4j
public class NotificationServiceImpl implements NotificationService {

    /** Followers processed per fan-out transaction. */
    static final int FANOUT_CHUNK_SIZE = 500;

    private static final String NOTIFICATION_DESTINATION = "/topic/notifications";

    private final NotificationRepository notificationRepository;
    private final UserRepository userRepository;
    private final PostRepository postRepository;
    private final PostImageRepository postImageRepository;
    private final FollowRepository followRepository;

    /**
     * SimpMessagingTemplate - Spring bean auto-injected, used to push messages
     * via WebSocket to a specific user.
     */
    private final SimpMessagingTemplate messagingTemplate;

    /** Separate bean so each fan-out chunk runs in its own REQUIRES_NEW transaction via the proxy. */
    private final NotificationBatchWriter batchWriter;


    @Override
    @Transactional
    public void createAndSend(String actorUsername, String recipientUsername,
                              NotificationType type, String postId) {
        // Do not notify oneself
        if (actorUsername.equals(recipientUsername)) return;

        User actor = userRepository.findByUsername(actorUsername).orElse(null);
        User recipient = userRepository.findByUsername(recipientUsername).orElse(null);
        if (actor == null || recipient == null) return;

        // Reference only: no SELECT for the post, the FK is all we need.
        Post post = postId != null ? postRepository.getReferenceById(postId) : null;

        Notification notification = Notification.builder()
                .actor(actor)
                .recipient(recipient)
                .type(type)
                .post(post)
                .build();
        notification = notificationRepository.save(notification);

        NotificationResponse response = NotificationResponse.builder()
                .id(notification.getId())
                .type(type.name())
                .actorUsername(actor.getUsername())
                .actorDisplayName(actor.getDisplayName())
                .actorAvatarUrl(actor.getAvatarUrl())
                .message(NotificationBatchWriter.buildMessage(type, actor.getDisplayName()))
                .postId(postId)
                .postThumbnailUrl(postId != null ? findThumbnailUrl(postId) : null)
                .isRead(notification.isRead())
                .createdAt(notification.getCreatedAt() != null ? notification.getCreatedAt() : LocalDateTime.now())
                .build();

        // Never push before the notification row is committed (the client may fetch it immediately).
        pushAfterCommit(recipientUsername, response);

        log.debug("Notification [{}] created: {} -> {}", type, actorUsername, recipientUsername);
    }

    /**
     * Intentionally NOT transactional: each chunk commits in its own transaction through
     * {@link NotificationBatchWriter}, so a huge follower list never holds one long transaction
     * and a failing chunk cannot roll back the others.
     */
    @Override
    public void notifyFollowers(String authorUsername, String postId) {
        User author = userRepository.findByUsername(authorUsername).orElse(null);
        if (author == null) {
            log.warn("Cannot fan out post {}: author {} not found", postId, authorUsername);
            return;
        }

        // Identical for every follower: compute once.
        NotificationBatchWriter.FanoutContext ctx = new NotificationBatchWriter.FanoutContext(
                author.getId(), author.getUsername(), author.getDisplayName(), author.getAvatarUrl(),
                postId, findThumbnailUrl(postId));

        String afterId = "";
        int total = 0;
        boolean hasNext = true;
        while (hasNext) {
            Slice<String> page;
            try {
                page = followRepository.findActiveFollowerIdsByFollowingId(
                        author.getId(), afterId, PageRequest.of(0, FANOUT_CHUNK_SIZE));
            } catch (Exception e) {
                // Cannot advance the cursor: stop instead of looping forever.
                log.error("Fan-out for post {} aborted after {} followers: {}", postId, total, e.getMessage());
                return;
            }
            List<String> followerIds = page.getContent();
            if (followerIds.isEmpty()) break;
            afterId = followerIds.get(followerIds.size() - 1);
            hasNext = page.hasNext();
            total += followerIds.size();

            try {
                List<NotificationBatchWriter.PushItem> pushes = batchWriter.writeChunk(ctx, followerIds);
                // The chunk transaction has committed by now: safe to push.
                for (NotificationBatchWriter.PushItem item : pushes) {
                    sendToUser(item.recipientUsername(), item.payload());
                }
            } catch (Exception e) {
                // A failed chunk must not stop the following chunks.
                log.warn("Fan-out chunk of {} followers failed for post {}: {}",
                        followerIds.size(), postId, e.getMessage());
            }
        }

        log.info("Notified {} followers of {} for new post {}", total, authorUsername, postId);
    }

    @Override
    @Transactional(readOnly = true)
    public Slice<NotificationResponse> getNotifications(String username, int page, int size) {
        Slice<Notification> slice = notificationRepository
                .findByRecipientUsernameOrderByCreatedAtDesc(username, PageRequest.of(page, size));

        // One batched query for every thumbnail of the page (no collection fetch-join, no N+1).
        Set<String> postIds = new LinkedHashSet<>();
        for (Notification n : slice.getContent()) {
            if (n.getPost() != null) postIds.add(n.getPost().getId());
        }
        Map<String, String> thumbnails = new HashMap<>();
        if (!postIds.isEmpty()) {
            for (PostImageRepository.PostThumbnail t : postImageRepository.findThumbnailsByPostIds(postIds)) {
                thumbnails.putIfAbsent(t.postId(), t.imageUrl());
            }
        }
        return slice.map(n -> mapToResponse(n, thumbnails));
    }

    @Override
    public long getUnreadCount(String username) {
        return notificationRepository.countByRecipientUsernameAndIsReadFalse(username);
    }

    @Override
    @Transactional
    public void markAllRead(String username) {
        notificationRepository.markAllReadByRecipientUsername(username);
    }

    /** Registers the WS push to run after the surrounding transaction commits (immediately if there is none). */
    private void pushAfterCommit(String username, NotificationResponse payload) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    sendToUser(username, payload);
                }
            });
        } else {
            sendToUser(username, payload);
        }
    }

    private String findThumbnailUrl(String postId) {
        List<String> urls = postImageRepository.findImageUrlsByPostId(postId, PageRequest.of(0, 1));
        return urls == null || urls.isEmpty() ? null : urls.get(0);
    }

    /**
     * Push message over WebSocket to a specific user.
     * Destination: /user/{username}/topic/notifications
     */
    private void sendToUser(String username, NotificationResponse payload) {
        try {
            messagingTemplate.convertAndSendToUser(username, NOTIFICATION_DESTINATION, payload);
        } catch (Exception e) {
            // User is offline - it's okay, DB saved it and they will see it when logging in again
            log.debug("Could not push WS notification to {} (likely offline): {}", username, e.getMessage());
        }
    }

    private NotificationResponse mapToResponse(Notification n, Map<String, String> thumbnails) {
        String message = buildMessage(n);
        String thumbnailUrl = n.getPost() != null ? thumbnails.get(n.getPost().getId()) : null;

        return NotificationResponse.builder()
                .id(n.getId())
                .type(n.getType().name())
                .actorUsername(n.getActor().getUsername())
                .actorDisplayName(n.getActor().getDisplayName())
                .actorAvatarUrl(n.getActor().getAvatarUrl())
                .message(message)
                .postId(n.getPost() != null ? n.getPost().getId() : null)
                .postThumbnailUrl(thumbnailUrl)
                .isRead(n.isRead())
                .createdAt(n.getCreatedAt())
                .build();
    }

    private String buildMessage(Notification n) {
        return NotificationBatchWriter.buildMessage(n.getType(), n.getActor().getDisplayName());
    }
}
