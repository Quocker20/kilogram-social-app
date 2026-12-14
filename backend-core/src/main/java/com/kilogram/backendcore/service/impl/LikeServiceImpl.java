package com.kilogram.backendcore.service.impl;

import com.kilogram.backendcore.dto.response.UserResponse;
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
import com.kilogram.backendcore.service.LikeService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Slf4j
public class LikeServiceImpl implements LikeService {

    private final LikeRepository likeRepository;
    private final PostRepository postRepository;
    private final UserRepository userRepository;
    private final UserInteractionRepository userInteractionRepository;
    private final ApplicationEventPublisher eventPublisher;

    @Override
    @Transactional
    public void likePost(String currentUsername, String postId) {
        User user = userRepository.findByUsername(currentUsername)
                .orElseThrow(() -> new NotFoundException("User not found"));

        lockActivePost(postId);

        // Atomic idempotent insert: 1 = row created, 0 = already liked (no-op, no counter change)
        if (likeRepository.insertIgnore(postId, user.getId()) == 0) {
            return;
        }

        Post postProxy = postRepository.getReferenceById(postId);

        postRepository.incrementLikeCount(postId);

        // Notify the post owner (handled after commit, asynchronously)
        postRepository.findOwnerUsernameById(postId).ifPresent(ownerUsername ->
                eventPublisher.publishEvent(
                        new NotificationRequestedEvent(currentUsername, ownerUsername, NotificationType.LIKE, postId)));

        logInteraction(user, postProxy, UserInteraction.InteractionType.LIKE);
        log.info("User {} liked post {}", currentUsername, postId);
    }

    @Override
    @Transactional
    public void unlikePost(String currentUsername, String postId) {
        User user = userRepository.findByUsername(currentUsername)
                .orElseThrow(() -> new NotFoundException("User not found"));

        lockActivePost(postId);

        // Number of deleted rows: 1 = unliked, 0 = was not liked (no-op, no counter change)
        if (likeRepository.deleteLike(postId, user.getId()) == 0) {
            return;
        }

        Post postProxy = postRepository.getReferenceById(postId);

        postRepository.decrementLikeCount(postId);

        logInteraction(user, postProxy, UserInteraction.InteractionType.UNLIKE);
        log.info("User {} unliked post {}", currentUsername, postId);
    }

    @Override
    @Transactional(readOnly = true)
    public Slice<UserResponse> getPostLikers(String postId, int page, int size) {
        requireActivePost(postId);

        Slice<User> likers = likeRepository.findLikersByPostId(postId, PageRequest.of(page, size));

        return likers.map(user -> UserResponse.builder()
                .id(user.getId())
                .username(user.getUsername())
                .displayName(user.getDisplayName())
                .avatarUrl(user.getAvatarUrl())
                .build());
    }

    private void requireActivePost(String postId) {
        if (!postRepository.existsActiveById(postId)) {
            throw new NotFoundException("Post not found");
        }
    }

    private void lockActivePost(String postId) {
        postRepository.lockActiveById(postId).orElseThrow(() -> new NotFoundException("Post not found"));
    }

    private void logInteraction(User user, Post post, UserInteraction.InteractionType type) {
        UserInteraction interaction = UserInteraction.builder()
                .user(user)
                .post(post)
                .interactionType(type)
                .build();
        userInteractionRepository.save(interaction);
    }
}