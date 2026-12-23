package com.kilogram.backendcore.repository;

import com.kilogram.backendcore.entity.Like;
import com.kilogram.backendcore.entity.User;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface LikeRepository extends JpaRepository<Like, Like.LikeId> {

    boolean existsByPostIdAndUserId(String postId, String userId);

    @Modifying
    @Query("DELETE FROM Like l WHERE l.post.id = :postId AND l.user.id = :userId")
    void deleteByPostIdAndUserId(@Param("postId") String postId, @Param("userId") String userId);

    /** Atomic idempotent like. Returns 1 if a row was inserted, 0 if the like already existed. */
    @Modifying
    @Query(value = "INSERT IGNORE INTO likes(post_id, user_id, created_at) VALUES (:postId, :userId, NOW())",
            nativeQuery = true)
    int insertIgnore(@Param("postId") String postId, @Param("userId") String userId);

    /** Returns the number of deleted rows (1 = unliked, 0 = was not liked). */
    @Modifying
    @Query("DELETE FROM Like l WHERE l.post.id = :postId AND l.user.id = :userId")
    int deleteLike(@Param("postId") String postId, @Param("userId") String userId);

    @Query("SELECT l.user FROM Like l WHERE l.post.id = :postId AND l.user.isActive = true")
    Slice<User> findLikersByPostId(@Param("postId") String postId, Pageable pageable);

    // Optimized batch query to fetch liked post IDs in a single call using IN clause
    @Query("SELECT l.post.id FROM Like l WHERE l.user.id = :userId AND l.post.id IN :postIds")
    List<String> findLikedPostIdsByUserAndPosts(@Param("userId") String userId, @Param("postIds") List<String> postIds);
}