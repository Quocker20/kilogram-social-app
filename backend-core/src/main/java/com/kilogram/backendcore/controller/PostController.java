package com.kilogram.backendcore.controller;

import com.kilogram.backendcore.dto.response.PostResponse;
import com.kilogram.backendcore.service.PostService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Slice;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.security.Principal;
import java.util.List;
import java.util.Set;

@RestController
@RequestMapping("/api/posts")
@RequiredArgsConstructor
@Slf4j
public class PostController {

    private final PostService postService;

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<PostResponse> createPost(
            Principal principal,
            @RequestPart(value = "content", required = false) String content,
            @RequestPart(value = "images", required = false) List<MultipartFile> images) {
        log.info("REST request to create post for user: {}", principal.getName());
        PostResponse response = postService.createPost(principal.getName(), content, images);
        return new ResponseEntity<>(response, HttpStatus.CREATED);
    }

    @GetMapping("/{postId}")
    public ResponseEntity<PostResponse> getPostById(@PathVariable String postId) {
        log.info("REST request to get post: {}", postId);
        return ResponseEntity.ok(postService.getPostById(postId));
    }

    @PutMapping(value = "/{postId}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<PostResponse> updatePost(
            Principal principal,
            @PathVariable String postId,
            @RequestPart(value = "content", required = false) String content,
            @RequestPart(value = "retainedImageIds", required = false) Set<String> retainedImageIds,
            @RequestPart(value = "newImages", required = false) List<MultipartFile> newImages) {
        log.info("REST request to update post {} by user: {}", postId, principal.getName());
        PostResponse response = postService.updatePost(principal.getName(), postId, content, retainedImageIds, newImages);
        return ResponseEntity.ok(response);
    }

    @DeleteMapping("/{postId}")
    public ResponseEntity<String> deletePost(Principal principal, @PathVariable String postId) {
        log.info("REST request to delete post {} by user: {}", postId, principal.getName());
        postService.deletePost(principal.getName(), postId);
        return ResponseEntity.ok("Post deleted successfully");
    }

    @GetMapping("/users/{username}")
    public ResponseEntity<Slice<PostResponse>> getUserPosts(
            @PathVariable String username,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "10") @Min(1) @Max(50) int size,
            Principal principal) {

        String currentUsername = (principal != null) ? principal.getName() : null;
        return ResponseEntity.ok(postService.getUserPosts(currentUsername, username, page, size));
    }

    @GetMapping("/feed")
    public ResponseEntity<Slice<PostResponse>> getNewsFeed(
            Principal principal,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "10") @Min(1) @Max(50) int size) {
        log.info("REST request to get news feed for user: {}, page: {}, size: {}", principal.getName(), page, size);
        return ResponseEntity.ok(postService.getNewsFeed(principal.getName(), page, size));
    }

    @GetMapping("/explore")
    public ResponseEntity<List<PostResponse>> getExploreFeed(
            Principal principal,
            @RequestParam(defaultValue = "20") @Min(1) @Max(50) int limit) {
        log.info("REST request to get explore feed for user: {}, limit: {}", principal.getName(), limit);
        return ResponseEntity.ok(postService.getExploreFeed(principal.getName(), limit));
    }

    @PostMapping("/explore/recommended")
    public ResponseEntity<List<PostResponse>> getRecommendedPosts(
            @RequestBody @Size(max = 100) List<@NotBlank String> recommendedPostIds) {
        log.info("REST request to get {} recommended posts", recommendedPostIds.size());
        return ResponseEntity.ok(postService.getRecommendedPosts(recommendedPostIds));
    }
}