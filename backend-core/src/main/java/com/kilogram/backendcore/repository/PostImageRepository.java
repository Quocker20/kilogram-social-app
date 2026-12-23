package com.kilogram.backendcore.repository;

import com.kilogram.backendcore.entity.PostImage;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface PostImageRepository extends JpaRepository<PostImage, String> {

    /**
     * Image URLs of a post ordered by display order. Pass PageRequest.of(0, 1) to get just the thumbnail
     * without loading the post or its image collection.
     */
    @Query("SELECT pi.imageUrl FROM PostImage pi WHERE pi.post.id = :postId ORDER BY pi.displayOrder ASC")
    List<String> findImageUrlsByPostId(@Param("postId") String postId, Pageable pageable);

    /** First image (lowest display order) of a post: one row per post. */
    record PostThumbnail(String postId, String imageUrl) {
    }

    /**
     * Thumbnails (first image) of many posts in ONE query. Lets paged queries avoid fetch-joining the
     * {@code images} collection (which forces Hibernate to paginate in memory) without an N+1 afterwards.
     * Ties on display order may yield several rows for a post; callers keep the first.
     */
    @Query("SELECT new com.kilogram.backendcore.repository.PostImageRepository$PostThumbnail(pi.post.id, pi.imageUrl) " +
           "FROM PostImage pi WHERE pi.post.id IN :postIds AND pi.displayOrder = " +
           "(SELECT MIN(p2.displayOrder) FROM PostImage p2 WHERE p2.post.id = pi.post.id)")
    List<PostThumbnail> findThumbnailsByPostIds(@Param("postIds") java.util.Collection<String> postIds);
}
