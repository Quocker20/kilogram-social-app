package com.kilogram.backendcore.service.impl;

import com.kilogram.backendcore.dto.response.PostImageResponse;
import com.kilogram.backendcore.dto.response.PostResponse;
import com.kilogram.backendcore.dto.response.UserResponse;
import com.kilogram.backendcore.entity.Post;
import com.kilogram.backendcore.entity.PostImage;
import com.kilogram.backendcore.entity.User;
import com.kilogram.backendcore.event.PostCreatedEvent;
import com.kilogram.backendcore.exception.ForbiddenException;
import com.kilogram.backendcore.exception.NotFoundException;
import com.kilogram.backendcore.repository.LikeRepository;
import com.kilogram.backendcore.repository.PostRepository;
import com.kilogram.backendcore.repository.UserRepository;
import com.kilogram.backendcore.service.ImageCleanupService;
import com.kilogram.backendcore.service.ImageService;
import com.kilogram.backendcore.service.PostService;
import com.kilogram.backendcore.service.ai.AiRecommendationClient;
import org.springframework.context.ApplicationEventPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;


@Service
@RequiredArgsConstructor
@Slf4j
public class PostServiceImpl implements PostService {

    private final PostRepository postRepository;
    private final UserRepository userRepository;
    private final LikeRepository likeRepository;
    private final ImageService imageService;
    private final ApplicationEventPublisher eventPublisher;
    private final TransactionTemplate transactionTemplate;
    private final ImageCleanupService imageCleanupService;
    private final AiRecommendationClient aiRecommendationClient;

    private static final int MAX_IMAGES_PER_POST = 10;
    private static final int EXPLORE_FALLBACK_DAYS = 7;

    /** Result of the write transaction of an update: the response plus Cloudinary assets to drop after commit. */
    private record UpdateResult(PostResponse response, List<String> removedPublicIds) {}

    /**
     * Cloudinary uploads run OUTSIDE any DB transaction (no connection held during HTTP calls).
     * Flow: validate -> upload -> short tx (save + publish event) -> on failure, delete what was uploaded.
     */
    @Override
    public PostResponse createPost(String currentUsername, String content, List<MultipartFile> images) {
        log.info("Creating new post for user: {}", currentUsername);

        User user = userRepository.findByUsername(currentUsername)
                .orElseThrow(() -> new IllegalArgumentException("User not found"));

        if (images == null || images.isEmpty()) {
            throw new IllegalArgumentException("Post must contain at least one image");
        }

        if (images.size() > MAX_IMAGES_PER_POST) {
            throw new IllegalArgumentException("Post cannot exceed 10 images");
        }

        if (images.stream().allMatch(MultipartFile::isEmpty)) {
            throw new IllegalArgumentException("Post must contain at least one image");
        }

        List<PostImage> uploadedImages = new ArrayList<>();
        List<String> uploadedPublicIds = new ArrayList<>();
        try {
            for (int i = 0; i < images.size(); i++) {
                MultipartFile imageFile = images.get(i);
                if (imageFile.isEmpty()) continue;

                Map<String, String> uploadResult = imageService.uploadImage(imageFile);
                uploadedPublicIds.add(uploadResult.get("public_id"));
                uploadedImages.add(PostImage.builder()
                        .imageUrl(uploadResult.get("url"))
                        .publicId(uploadResult.get("public_id"))
                        .displayOrder(i)
                        .build());
            }

            return transactionTemplate.execute(status -> {
                Post post = Post.builder()
                        .user(user)
                        .content(content)
                        .build();
                uploadedImages.forEach(post::addImage);

                Post savedPost = postRepository.save(post);

                // Published inside the tx: the listener fires AFTER_COMMIT so the post row is
                // guaranteed to be visible in DB before the async fan-out reads it.
                eventPublisher.publishEvent(new PostCreatedEvent(currentUsername, savedPost.getId()));

                return mapToPostResponse(savedPost);
            });
        } catch (RuntimeException e) {
            // Compensation: nothing was committed, so the freshly uploaded assets are orphans.
            deleteAssetsQuietly(uploadedPublicIds);
            throw e;
        }
    }

    @Override
    @Transactional(readOnly = true)
    public PostResponse getPostById(String postId) {
        Post post = postRepository.findById(postId)
                .orElseThrow(() -> new NotFoundException("Post not found"));
        if (!post.getUser().isActive()) {
            throw new NotFoundException("Post not found");
        }
        return mapToPostResponse(post);
    }

    /**
     * Update flow (no DB connection held while talking to Cloudinary):
     * (1) read-only tx: load, authorize, validate image set
     * (2) upload new images outside any tx
     * (3) short write tx: re-load, apply changes, save, remember removed assets
     * (4) after commit: delete removed assets asynchronously; any failure in (2)/(3) deletes the new uploads.
     */
    @Override
    public PostResponse updatePost(String currentUsername, String postId, String content, Set<String> retainedImageIds, List<MultipartFile> newImages) {
        Set<String> safeRetainedIds = (retainedImageIds != null) ? retainedImageIds : new HashSet<>();
        List<MultipartFile> filesToUpload = (newImages != null)
                ? newImages.stream().filter(f -> !f.isEmpty()).collect(Collectors.toList())
                : List.of();

        readOnlyTemplate().executeWithoutResult(status -> {
            Post post = loadOwnedPost(currentUsername, postId, "edit");
            validateImageSet(post, safeRetainedIds, filesToUpload.size());
        });

        List<String> newPublicIds = new ArrayList<>();
        UpdateResult result;
        try {
            List<PostImage> uploadedImages = new ArrayList<>();
            for (MultipartFile imageFile : filesToUpload) {
                Map<String, String> uploadResult = imageService.uploadImage(imageFile);
                newPublicIds.add(uploadResult.get("public_id"));
                uploadedImages.add(PostImage.builder()
                        .imageUrl(uploadResult.get("url"))
                        .publicId(uploadResult.get("public_id"))
                        .build());
            }

            result = transactionTemplate.execute(status -> {
                Post post = loadOwnedPost(currentUsername, postId, "edit");
                validateImageSet(post, safeRetainedIds, uploadedImages.size());

                post.setContent(content);

                List<String> removedPublicIds = new ArrayList<>();
                Iterator<PostImage> iterator = post.getImages().iterator();
                while (iterator.hasNext()) {
                    PostImage image = iterator.next();
                    if (!safeRetainedIds.contains(image.getId())) {
                        if (image.getPublicId() != null && !image.getPublicId().isEmpty()) {
                            removedPublicIds.add(image.getPublicId());
                        }
                        iterator.remove();
                    }
                }

                uploadedImages.forEach(post::addImage);

                List<PostImage> finalImages = post.getImages();
                for (int i = 0; i < finalImages.size(); i++) {
                    finalImages.get(i).setDisplayOrder(i);
                }

                Post updatedPost = postRepository.save(post);
                return new UpdateResult(mapToPostResponse(updatedPost), removedPublicIds);
            });
        } catch (RuntimeException e) {
            // Compensation: old images are untouched, drop what we just uploaded.
            deleteAssetsQuietly(newPublicIds);
            throw e;
        }

        // Committed: the replaced images are now unreferenced. Best-effort, async, never fails the request.
        deleteAssetsQuietly(result.removedPublicIds());
        log.info("Post {} updated successfully by {}", postId, currentUsername);
        return result.response();
    }

    @Override
    public void deletePost(String currentUsername, String postId) {
        List<String> publicIds = transactionTemplate.execute(status -> {
            Post post = loadOwnedPost(currentUsername, postId, "delete");
            List<String> ids = post.getImages().stream()
                    .map(PostImage::getPublicId)
                    .filter(id -> id != null && !id.isEmpty())
                    .collect(Collectors.toList());
            postRepository.delete(post);
            return ids;
        });

        deleteAssetsQuietly(publicIds);
        log.info("Post {} deleted successfully by {}", postId, currentUsername);
    }

    private Post loadOwnedPost(String currentUsername, String postId, String action) {
        Post post = postRepository.findActiveById(postId)
                .orElseThrow(() -> new NotFoundException("Post not found"));
        if (!post.getUser().getUsername().equals(currentUsername)) {
            log.warn("User {} attempted to {} post {} without permission", currentUsername, action, postId);
            throw new ForbiddenException("You do not have permission to " + action + " this post");
        }
        return post;
    }

    private void validateImageSet(Post post, Set<String> retainedImageIds, int newImagesCount) {
        Set<String> existingIds = post.getImages().stream().map(PostImage::getId).collect(Collectors.toSet());
        if (!existingIds.containsAll(retainedImageIds)) {
            throw new IllegalArgumentException("Retained image does not belong to this post");
        }
        int totalImages = retainedImageIds.size() + newImagesCount;
        if (totalImages == 0) {
            throw new IllegalArgumentException("Post must contain at least one image");
        }
        if (totalImages > MAX_IMAGES_PER_POST) {
            throw new IllegalArgumentException("Post cannot exceed 10 images in total");
        }
    }

    private TransactionTemplate readOnlyTemplate() {
        TransactionTemplate template = new TransactionTemplate(transactionTemplate.getTransactionManager());
        template.setReadOnly(true);
        return template;
    }

    /** Hands assets to the async cleaner; a rejected/failed hand-off must never affect the caller. */
    private void deleteAssetsQuietly(List<String> publicIds) {
        if (publicIds == null || publicIds.isEmpty()) return;
        try {
            imageCleanupService.deleteAsync(publicIds);
        } catch (RuntimeException e) {
            log.warn("Could not schedule Cloudinary cleanup for {}: {}", publicIds, e.toString());
        }
    }

    @Override
    @Transactional(readOnly = true)
    public Slice<PostResponse> getUserPosts(String currentUsername, String username, int page, int size) {
        User targetUser = userRepository.findByUsernameAndIsActiveTrue(username)
                .orElseThrow(() -> new NotFoundException("User not found"));

        Pageable pageable = PageRequest.of(page, size);
        Slice<Post> postsSlice = postRepository.findByUserIdOrderByCreatedAtDesc(targetUser.getId(), pageable);

        if (!postsSlice.hasContent()) {
            return postsSlice.map(this::mapToPostResponse);
        }

        // Check like status for the current viewer
        User currentUser = (currentUsername != null) ? userRepository.findByUsername(currentUsername).orElse(null) : null;
        Set<String> likedPostIdsSet = new HashSet<>();

        if (currentUser != null) {
            List<String> postIds = postsSlice.getContent().stream()
                    .map(Post::getId)
                    .collect(Collectors.toList());
            List<String> likedPostIdsList = likeRepository.findLikedPostIdsByUserAndPosts(currentUser.getId(), postIds);
            likedPostIdsSet.addAll(likedPostIdsList);
        }

        return postsSlice.map(post -> {
            PostResponse response = mapToPostResponse(post);
            response.setLikedByMe(likedPostIdsSet.contains(post.getId()));
            return response;
        });
    }

    @Override
    @Transactional(readOnly = true)
    public Slice<PostResponse> getNewsFeed(String currentUsername, int page, int size) {
        User currentUser = userRepository.findByUsername(currentUsername)
                .orElseThrow(() -> new IllegalArgumentException("User not found"));
        Pageable pageable = PageRequest.of(page, size);
        Slice<Post> postsSlice = postRepository.findPostsFromFollowedUsers(currentUser.getId(), pageable);
        if (!postsSlice.hasContent()) {
            return postsSlice.map(this::mapToPostResponse);
        }
        List<String> postIds = postsSlice.getContent().stream().map(Post::getId).collect(Collectors.toList());
        List<String> likedPostIdsList = likeRepository.findLikedPostIdsByUserAndPosts(currentUser.getId(), postIds);
        Set<String> likedPostIdsSet = new HashSet<>(likedPostIdsList);
        return postsSlice.map(post -> {
            PostResponse response = mapToPostResponse(post);
            response.setLikedByMe(likedPostIdsSet.contains(post.getId()));
            return response;
        });
    }

    @Override
    @Transactional(readOnly = true)
    public List<PostResponse> getRecommendedPosts(List<String> recommendedPostIds) {
        return hydrateRecommended(recommendedPostIds);
    }

    private List<PostResponse> hydrateRecommended(List<String> recommendedPostIds) {
        if (recommendedPostIds == null || recommendedPostIds.isEmpty()) return List.of();
        List<Post> unorderedPosts = postRepository.findActiveByIdIn(recommendedPostIds);
        Map<String, Post> postMap = unorderedPosts.stream().collect(Collectors.toMap(Post::getId, p -> p));
        return recommendedPostIds.stream().filter(postMap::containsKey).map(postMap::get).map(this::mapToPostResponse).collect(Collectors.toList());
    }

    /**
     * Deliberately NOT @Transactional: the AI-service HTTP call must not hold a DB connection.
     * Entities are only touched inside the short read-only transaction (open-in-view is off,
     * and calling a @Transactional sibling method here would bypass the proxy).
     */
    @Override
    public List<PostResponse> getExploreFeed(String currentUsername, int limit) {
        if (limit < 1) return List.of();

        User currentUser = userRepository.findByUsername(currentUsername)
                .orElseThrow(() -> new IllegalArgumentException("User not found"));
        String userId = currentUser.getId();

        Optional<List<String>> recommendedIds = aiRecommendationClient.fetchExploreIds(userId, limit);

        return readOnlyTemplate().execute(status -> {
            if (recommendedIds.isPresent() && !recommendedIds.get().isEmpty()) {
                List<PostResponse> recommended = hydrateRecommended(recommendedIds.get());
                if (!recommended.isEmpty()) return recommended;
            }
            return popularFallback(userId, limit);
        });
    }

    /** AI unavailable/empty: recent popular posts from other users. */
    private List<PostResponse> popularFallback(String userId, int limit) {
        List<Post> candidates = postRepository.findRecentPopular(
                LocalDateTime.now().minusDays(EXPLORE_FALLBACK_DAYS), PageRequest.of(0, limit * 2));
        if (candidates.isEmpty()) {
            // Quiet week: an all-time popular feed is better than an empty Explore page
            candidates = postRepository.findRecentPopular(
                    LocalDateTime.of(1970, 1, 1, 0, 0), PageRequest.of(0, limit * 2));
        }
        return candidates.stream()
                .filter(p -> !p.getUser().getId().equals(userId))
                .limit(limit)
                .map(this::mapToPostResponse)
                .collect(Collectors.toList());
    }

    private PostResponse mapToPostResponse(Post post) {
        List<PostImageResponse> imageResponses = post.getImages().stream()
                .map(img -> PostImageResponse.builder()
                        .id(img.getId())
                        .imageUrl(img.getImageUrl())
                        .displayOrder(img.getDisplayOrder())
                        .build())
                .collect(Collectors.toList());
        UserResponse authorResponse = UserResponse.builder()
                .id(post.getUser().getId())
                .username(post.getUser().getUsername())
                .displayName(post.getUser().getDisplayName())
                .avatarUrl(post.getUser().getAvatarUrl())
                .build();
        return PostResponse.builder()
                .id(post.getId())
                .content(post.getContent())
                .likeCount(post.getLikeCount())
                .commentCount(post.getCommentCount())
                .createdAt(post.getCreatedAt())
                .updatedAt(post.getUpdatedAt())
                .author(authorResponse)
                .images(imageResponses)
                .build();
    }
}