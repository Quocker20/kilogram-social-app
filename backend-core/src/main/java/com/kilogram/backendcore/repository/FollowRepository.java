package com.kilogram.backendcore.repository;

import com.kilogram.backendcore.entity.Follow;
import com.kilogram.backendcore.entity.User;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;

/**
 * Repository for managing Follow entities.
 */
@Repository
public interface FollowRepository extends JpaRepository<Follow, Follow.FollowId> {

    Optional<Follow> findByFollowerAndFollowing(User follower, User following);

    boolean existsByFollowerAndFollowing(User follower, User following);

    /** Atomic idempotent follow. Returns 1 if a row was inserted, 0 if already following. */
    @Modifying
    @Query(value = "INSERT IGNORE INTO follows(follower_id, following_id, created_at) VALUES (:followerId, :followingId, NOW())",
            nativeQuery = true)
    int insertIgnore(@Param("followerId") String followerId, @Param("followingId") String followingId);

    /** Returns the number of deleted rows (1 = unfollowed, 0 = was not following). */
    @Modifying
    @Query("DELETE FROM Follow f WHERE f.follower.id = :followerId AND f.following.id = :followingId")
    int deleteFollow(@Param("followerId") String followerId, @Param("followingId") String followingId);

    boolean existsByFollowerIdAndFollowingId(String followerId, String followingId);

    /**
     * Keyset page of active follower ids (ordered by id, strictly greater than afterId).
     * Pass an empty string as afterId for the first page.
     */
    @Query("SELECT f.follower.id FROM Follow f WHERE f.following.id = :followingId " +
           "AND f.follower.isActive = true AND f.follower.id > :afterId ORDER BY f.follower.id")
    Slice<String> findActiveFollowerIdsByFollowingId(@Param("followingId") String followingId,
                                                     @Param("afterId") String afterId,
                                                     Pageable pageable);

    @Query("SELECT f.follower FROM Follow f WHERE f.following.username = :username AND f.follower.isActive = true ORDER BY f.createdAt DESC")
    Slice<User> findFollowersByFollowingUsername(@Param("username") String username, Pageable pageable);

    @Query("SELECT f.following FROM Follow f WHERE f.follower.username = :username AND f.following.isActive = true ORDER BY f.createdAt DESC")
    Slice<User> findFollowingByFollowerUsername(@Param("username") String username, Pageable pageable);

    /**
     * Lấy toàn bộ username của các follower (không phân trang).
     * Dùng để fan-out thông báo tới tất cả follower khi user đăng bài mới.
     */
    @Query("SELECT f.follower.username FROM Follow f " +
           "WHERE f.following.username = :username AND f.follower.isActive = true")
    java.util.List<String> findFollowerUsernamesByFollowingUsername(@Param("username") String username);
}