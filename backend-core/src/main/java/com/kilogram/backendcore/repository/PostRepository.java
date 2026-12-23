package com.kilogram.backendcore.repository;

import com.kilogram.backendcore.entity.Post;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface PostRepository extends JpaRepository<Post, String> {

    @Query("SELECT p FROM Post p WHERE p.user.id = :userId AND p.user.isActive = true ORDER BY p.createdAt DESC")
    @EntityGraph(attributePaths = {"user"})
    Slice<Post> findByUserIdOrderByCreatedAtDesc(@Param("userId") String userId, Pageable pageable);

    /**
     * Retrieves a slice of posts from users that the current user follows.
     * Uses JOIN FETCH to eagerly load the associated user, preventing N+1 query issues.
     *
     * @param currentUserId the ID of the user requesting the feed
     * @param pageable      pagination information (infinite scroll)
     * @return a slice of Post entities
     */
    @Query("SELECT p FROM Post p JOIN FETCH p.user JOIN Follow f ON p.user.id = f.following.id WHERE f.follower.id = :currentUserId AND p.user.isActive = true ORDER BY p.createdAt DESC")
    Slice<Post> findPostsFromFollowedUsers(@Param("currentUserId") String currentUserId, Pageable pageable);

    @EntityGraph(attributePaths = {"user"})
    @Query("SELECT p FROM Post p WHERE p.id IN :postIds AND p.user.isActive = true")
    List<Post> findActiveByIdIn(@Param("postIds") List<String> postIds);

    /** True when the post exists and its author is active (deactivated authors' posts are hidden). */
    @Query("SELECT COUNT(p) > 0 FROM Post p WHERE p.id = :postId AND p.user.isActive = true")
    boolean existsActiveById(@Param("postId") String postId);

    @EntityGraph(attributePaths = {"user"})
    @Query("SELECT p FROM Post p WHERE p.id = :postId AND p.user.isActive = true")
    Optional<Post> findActiveById(@Param("postId") String postId);

    /** Fallback for the explore feed when the AI service is unavailable. */
    @EntityGraph(attributePaths = {"user"})
    @Query("SELECT p FROM Post p WHERE p.user.isActive = true AND p.createdAt >= :since " +
           "ORDER BY p.likeCount DESC, p.createdAt DESC")
    List<Post> findRecentPopular(@Param("since") LocalDateTime since, Pageable pageable);

    /** Row lock on the (active) post: serializes like/unlike per post and avoids FK S->X lock-upgrade deadlocks. */
    @Query(value = "SELECT p.id FROM posts p WHERE p.id = :postId AND EXISTS (SELECT 1 FROM users u WHERE u.id = p.user_id AND u.is_active = 1) FOR UPDATE", nativeQuery = true)
    java.util.Optional<String> lockActiveById(@Param("postId") String postId);

    @Modifying
    @Query("UPDATE Post p SET p.likeCount = p.likeCount + 1 WHERE p.id = :postId")
    void incrementLikeCount(@Param("postId") String postId);

    @Modifying
    @Query("UPDATE Post p SET p.likeCount = p.likeCount - 1 WHERE p.id = :postId AND p.likeCount > 0")
    void decrementLikeCount(@Param("postId") String postId);

    @Modifying
    @Query("UPDATE Post p SET p.commentCount = p.commentCount + 1 WHERE p.id = :postId")
    void incrementCommentCount(@Param("postId") String postId);

    @Modifying
    @Query("UPDATE Post p SET p.commentCount = p.commentCount - 1 WHERE p.id = :postId AND p.commentCount > 0")
    void decrementCommentCount(@Param("postId") String postId);

    /**
     * Lấy username của owner bài viết — dùng để gửi thông báo khi có like/comment.
     * Chỉ lấy đúng một field, không cần load toàn bộ Post entity.
     */
    @Query("SELECT p.user.username FROM Post p WHERE p.id = :postId")
    java.util.Optional<String> findOwnerUsernameById(@Param("postId") String postId);
}