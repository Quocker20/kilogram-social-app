package com.kilogram.backendcore.repository;

import com.kilogram.backendcore.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface UserRepository extends JpaRepository<User, String> {

    Optional<User> findByUsername(String username);

    Optional<User> findByUsernameAndIsActiveTrue(String username);

    boolean existsByUsername(String username);

    @Query("SELECT u FROM User u WHERE u.id != :currentUserId AND u.isActive = true AND " +
           "u.id NOT IN (SELECT f.following.id FROM Follow f WHERE f.follower.id = :currentUserId) " +
           "ORDER BY u.numOfFollowers DESC")
    List<User> findSuggestions(@Param("currentUserId") String currentUserId, org.springframework.data.domain.Pageable pageable);

    /**
     * Searches for active users where the keyword matches either username or display name.
     * Case-insensitive search using LOWER().
     */
    @Query("SELECT u FROM User u WHERE u.isActive = true AND " +
            "(LOWER(u.username) LIKE LOWER(CONCAT('%', :keyword, '%')) OR " +
            "LOWER(u.displayName) LIKE LOWER(CONCAT('%', :keyword, '%')))")
    List<User> searchActiveUsersByKeyword(@Param("keyword") String keyword);

    /** Pageable variant (bounded result set) of the keyword search. */
    @Query("SELECT u FROM User u WHERE u.isActive = true AND " +
            "(LOWER(u.username) LIKE LOWER(CONCAT('%', :keyword, '%')) OR " +
            "LOWER(u.displayName) LIKE LOWER(CONCAT('%', :keyword, '%')))")
    List<User> searchActiveUsersByKeyword(@Param("keyword") String keyword, org.springframework.data.domain.Pageable pageable);

    /** Invalidates every JWT issued before this call (token claim "tv" no longer matches). */
    @Modifying
    @Query("UPDATE User u SET u.tokenVersion = u.tokenVersion + 1 WHERE u.id = :userId")
    int incrementTokenVersion(@Param("userId") String userId);

    /**
     * Authoritative token version straight from the database (scalar query: never served from the
     * persistence context). Read it right after {@link #incrementTokenVersion} in the same transaction:
     * the UPDATE holds the row lock, so the value read is exactly the one this call produced.
     */
    @Query("SELECT u.tokenVersion FROM User u WHERE u.id = :userId")
    int findTokenVersionById(@Param("userId") String userId);

    @Modifying
    @Query("UPDATE User u SET u.numOfFollowers = u.numOfFollowers + 1 WHERE u.id = :userId")
    void incrementFollowerCount(@Param("userId") String userId);

    @Modifying
    @Query("UPDATE User u SET u.numOfFollowers = u.numOfFollowers - 1 WHERE u.id = :userId AND u.numOfFollowers > 0")
    void decrementFollowerCount(@Param("userId") String userId);

    @Modifying
    @Query("UPDATE User u SET u.numOfFollowing = u.numOfFollowing + 1 WHERE u.id = :userId")
    void incrementFollowingCount(@Param("userId") String userId);

    @Modifying
    @Query("UPDATE User u SET u.numOfFollowing = u.numOfFollowing - 1 WHERE u.id = :userId AND u.numOfFollowing > 0")
    void decrementFollowingCount(@Param("userId") String userId);

    /** Locks both user rows in id order so concurrent follow/unfollow cannot deadlock on counter updates. */
    @Query(value = "SELECT id FROM users WHERE id IN (:a, :b) ORDER BY id FOR UPDATE", nativeQuery = true)
    java.util.List<String> lockPair(@Param("a") String a, @Param("b") String b);
}