package com.kilogram.backendcore.service.impl;

import com.kilogram.backendcore.dto.request.ChangePasswordRequest;
import com.kilogram.backendcore.dto.request.UpdateProfileRequest;
import com.kilogram.backendcore.dto.request.UserRegistrationRequest;
import com.kilogram.backendcore.dto.request.LoginRequest;
import com.kilogram.backendcore.dto.response.AuthResponse;
import com.kilogram.backendcore.dto.response.UserResponse;
import com.kilogram.backendcore.entity.Follow;
import com.kilogram.backendcore.entity.User;
import com.kilogram.backendcore.exception.NotFoundException;
import com.kilogram.backendcore.repository.FollowRepository;
import com.kilogram.backendcore.repository.UserRepository;
import com.kilogram.backendcore.security.JwtTokenProvider;
import com.kilogram.backendcore.security.LoginAttemptService;
import com.kilogram.backendcore.service.ImageCleanupService;
import com.kilogram.backendcore.service.ImageService;
import com.kilogram.backendcore.service.UserService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.data.redis.core.RedisTemplate;

import java.util.Map;
import java.util.Optional;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * Implementation of UserService handling core user operations like registration, profile retrieval, and social interactions.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class UserServiceImpl implements UserService {

    private final UserRepository userRepository;
    private final FollowRepository followRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;
    private final AuthenticationManager authenticationManager;
    private final ImageService imageService;
    private final ImageCleanupService imageCleanupService;
    private final TransactionTemplate transactionTemplate;
    private final RedisTemplate<String, Object> redisTemplate;
    private final ObjectMapper objectMapper;
    private final LoginAttemptService loginAttemptService;

    private static final String SUGGESTION_CACHE_PREFIX = "suggestions:popular:";
    private static final long CACHE_TTL_MINUTES = 30;

    @Override
    @Transactional
    public UserResponse registerUser(UserRegistrationRequest request) {
        log.info("Starting registration process for username: {}", request.getUsername());

        if (userRepository.existsByUsername(request.getUsername())) {
            log.warn("Registration failed: Username '{}' already exists", request.getUsername());
            throw new IllegalArgumentException("Username is already taken");
        }

        log.debug("Hashing password for user: {}", request.getUsername());
        String encodedPassword = passwordEncoder.encode(request.getPassword());

        User user = User.builder()
                .username(request.getUsername())
                .password(encodedPassword)
                .displayName(request.getDisplayName())
                .dob(request.getDob())
                .build();

        User savedUser = userRepository.save(user);

        log.info("Registration successful. Created User with ID: {}", savedUser.getId());

        return mapToUserResponse(savedUser);
    }

    @Override
    @Transactional(readOnly = true)
    public UserResponse getUserProfile(String currentUsername, String targetUsername) {
        log.info("Fetching profile information for username: {}", targetUsername);

        User targetUser = userRepository.findByUsernameAndIsActiveTrue(targetUsername)
                .orElseThrow(() -> {
                    log.error("Data retrieval error: User '{}' not found", targetUsername);
                    return new NotFoundException("User not found with username: " + targetUsername);
                });

        UserResponse response = mapToUserResponse(targetUser);

        if (currentUsername != null && !currentUsername.equals(targetUsername)) {
            userRepository.findByUsername(currentUsername).ifPresent(currentUser -> {
                boolean isFollowing = followRepository.existsByFollowerIdAndFollowingId(
                        currentUser.getId(), targetUser.getId());
                response.setFollowing(isFollowing);
            });
        }
        
        return response;
    }

    private UserResponse mapToUserResponse(User user) {
        return UserResponse.builder()
                .id(user.getId())
                .username(user.getUsername())
                .displayName(user.getDisplayName())
                .avatarUrl(user.getAvatarUrl())
                .bio(user.getBio())
                .numOfFollowers(user.getNumOfFollowers())
                .numOfFollowing(user.getNumOfFollowing())
                .createdAt(user.getCreatedAt())
                .build();
    }

    @Override
    @Transactional
    public AuthResponse loginUser(LoginRequest request, String clientIp) {
        log.info("Processing login request for user: {}", request.getUsername());

        // Lockout is checked BEFORE bcrypt so a locked key costs nothing and leaks nothing
        loginAttemptService.checkAllowed(request.getUsername(), clientIp);

        Authentication authentication;
        try {
            authentication = authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(
                            request.getUsername(),
                            request.getPassword()
                    )
            );
        } catch (AuthenticationException ex) {
            loginAttemptService.onFailure(request.getUsername(), clientIp);
            throw ex;
        }
        loginAttemptService.onSuccess(request.getUsername());

        User user = (User) authentication.getPrincipal();

        String accessToken = jwtTokenProvider.generateToken(user.getUsername(), user.getTokenVersion());

        UserResponse userResponse = UserResponse.builder()
                .id(user.getId())
                .username(user.getUsername())
                .displayName(user.getDisplayName())
                .avatarUrl(user.getAvatarUrl())
                .build();

        log.info("Login successful for user: {}", request.getUsername());

        return AuthResponse.builder()
                .accessToken(accessToken)
                .user(userResponse)
                .build();
    }

    /**
     * Avatar flow (no DB connection held while talking to Cloudinary):
     * validate -> upload new avatar outside any tx -> short tx saving the new url/publicId
     * -> after commit delete the old avatar asynchronously; any failure before commit deletes the new upload.
     */
    @Override
    public UserResponse updateProfile(String currentUsername, UpdateProfileRequest request, MultipartFile avatarFile) {
        log.info("Processing profile update for user: {}", currentUsername);

        userRepository.findByUsername(currentUsername)
                .orElseThrow(() -> {
                    log.error("Update failed: User '{}' not found in database", currentUsername);
                    return new IllegalArgumentException("User not found");
                });

        Map<String, String> uploadResult = null;
        if (avatarFile != null && !avatarFile.isEmpty()) {
            log.debug("Uploading new avatar for user {}", currentUsername);
            uploadResult = imageService.uploadImage(avatarFile);
        }
        final Map<String, String> uploadedAvatar = uploadResult;

        String oldAvatarPublicId;
        UserResponse response;
        try {
            Object[] txResult = transactionTemplate.execute(status -> {
                User user = userRepository.findByUsername(currentUsername)
                        .orElseThrow(() -> new IllegalArgumentException("User not found"));

                if (request.getDisplayName() != null && !request.getDisplayName().trim().isEmpty()) {
                    log.debug("Updating display name for user {}", currentUsername);
                    user.setDisplayName(request.getDisplayName().trim());
                }

                if (request.getBio() != null) {
                    log.debug("Updating bio for user {}", currentUsername);
                    user.setBio(request.getBio().trim());
                }

                String replacedPublicId = null;
                if (uploadedAvatar != null) {
                    replacedPublicId = user.getAvatarPublicId();
                    user.setAvatarUrl(uploadedAvatar.get("url"));
                    user.setAvatarPublicId(uploadedAvatar.get("public_id"));
                }

                User savedUser = userRepository.save(user);
                return new Object[]{mapToUserResponse(savedUser), replacedPublicId};
            });
            response = (UserResponse) txResult[0];
            oldAvatarPublicId = (String) txResult[1];
        } catch (RuntimeException e) {
            // Compensation: DB unchanged, so the avatar we just uploaded is an orphan.
            if (uploadedAvatar != null) {
                deleteAssetsQuietly(List.of(uploadedAvatar.get("public_id")));
            }
            throw e;
        }

        // Committed: the previous avatar is unreferenced now. Best-effort, async.
        if (oldAvatarPublicId != null && !oldAvatarPublicId.isEmpty()) {
            deleteAssetsQuietly(List.of(oldAvatarPublicId));
        }
        log.info("Profile updated successfully for user: {}", currentUsername);
        return response;
    }

    /** A failed/rejected hand-off to the async cleaner must never fail the request. */
    private void deleteAssetsQuietly(List<String> publicIds) {
        try {
            imageCleanupService.deleteAsync(publicIds);
        } catch (RuntimeException e) {
            log.warn("Could not schedule Cloudinary cleanup for {}: {}", publicIds, e.toString());
        }
    }

    @Override
    @Transactional
    public AuthResponse changePassword(String currentUsername, ChangePasswordRequest request) {
        log.info("Processing password change request for user: {}", currentUsername);

        User user = userRepository.findByUsername(currentUsername)
                .orElseThrow(() -> {
                    log.error("Password change failed: User '{}' not found", currentUsername);
                    return new IllegalArgumentException("User not found");
                });

        if (!passwordEncoder.matches(request.getOldPassword(), user.getPassword())) {
            log.warn("Password change failed: Incorrect old password provided for user '{}'", currentUsername);
            throw new IllegalArgumentException("Incorrect current password");
        }

        if (passwordEncoder.matches(request.getNewPassword(), user.getPassword())) {
            log.warn("Password change failed: New password is the same as the old password for user '{}'", currentUsername);
            throw new IllegalArgumentException("New password cannot be the same as the current password");
        }

        log.debug("Encoding and saving new password for user {}", currentUsername);
        user.setPassword(passwordEncoder.encode(request.getNewPassword()));
        userRepository.save(user);

        // Revoke every token issued so far (other sessions); the caller gets a fresh one below.
        // The query flushes the new hash first, and the in-memory entity is not touched by it.
        // The version is then READ BACK from the database: the UPDATE holds the row lock, so a concurrent
        // change cannot interleave and "tokenVersion + 1" computed from a stale entity can never be issued.
        userRepository.incrementTokenVersion(user.getId());
        int newTokenVersion = userRepository.findTokenVersionById(user.getId());
        String accessToken = jwtTokenProvider.generateToken(user.getUsername(), newTokenVersion);

        log.info("Password changed successfully for user: {}", currentUsername);

        return AuthResponse.builder()
                .accessToken(accessToken)
                .user(UserResponse.builder()
                        .id(user.getId())
                        .username(user.getUsername())
                        .displayName(user.getDisplayName())
                        .avatarUrl(user.getAvatarUrl())
                        .build())
                .build();
    }

    @Override
    @Transactional
    public void deactivateAccount(String currentUsername) {
        log.info("Processing account deactivation for user: {}", currentUsername);

        User user = userRepository.findByUsername(currentUsername)
                .orElseThrow(() -> {
                    log.error("Deactivation failed: User '{}' not found", currentUsername);
                    return new IllegalArgumentException("User not found");
                });

        if (!user.isActive()) {
            log.warn("Account is already deactivated for user: {}", currentUsername);
            throw new IllegalStateException("Account is already deactivated");
        }

        user.setActive(false);
        userRepository.save(user);
        // Every JWT / WebSocket session issued so far dies immediately
        userRepository.incrementTokenVersion(user.getId());

        log.info("Account successfully deactivated for user: {}", currentUsername);
    }

    @Override
    @Transactional(readOnly = true)
    public List<UserResponse> searchUsers(String keyword) {
        log.info("Processing user search with keyword: {}", keyword);

        if (keyword == null || keyword.trim().isEmpty()) {
            log.debug("Search keyword is empty, returning empty list");
            return java.util.Collections.emptyList();
        }

        List<User> users = userRepository.searchActiveUsersByKeyword(keyword.trim(), PageRequest.of(0, 20));
        log.info("Found {} active users matching the keyword", users.size());

        return users.stream()
                .map(this::mapToUserResponse)
                .collect(Collectors.toList());
    }

    @Override
    @Transactional
    public boolean toggleFollow(String currentUsername, String targetUsername) {
        if (currentUsername.equals(targetUsername)) {
            log.warn("User {} attempted to follow themselves", currentUsername);
            throw new IllegalArgumentException("You cannot follow yourself");
        }

        User currentUser = userRepository.findByUsername(currentUsername)
                .orElseThrow(() -> new NotFoundException("Current user not found"));

        User targetUser = userRepository.findByUsernameAndIsActiveTrue(targetUsername)
                .orElseThrow(() -> new NotFoundException("Target user not found"));

        // Atomic toggle: counters change only when a row really changed.
        // 1) try to unfollow; 2) otherwise try an idempotent insert (0 = lost a race, already following).
        userRepository.lockPair(currentUser.getId(), targetUser.getId());
        boolean nowFollowing;
        if (followRepository.deleteFollow(currentUser.getId(), targetUser.getId()) == 1) {
            log.info("User {} unfollowed {}", currentUsername, targetUsername);
            userRepository.decrementFollowingCount(currentUser.getId());
            userRepository.decrementFollowerCount(targetUser.getId());
            nowFollowing = false;
        } else {
            if (followRepository.insertIgnore(currentUser.getId(), targetUser.getId()) == 1) {
                log.info("User {} followed {}", currentUsername, targetUsername);
                userRepository.incrementFollowingCount(currentUser.getId());
                userRepository.incrementFollowerCount(targetUser.getId());
            } else {
                log.info("User {} already follows {} (concurrent request), no counter change",
                        currentUsername, targetUsername);
            }
            nowFollowing = true;
        }

        try {
            redisTemplate.delete(SUGGESTION_CACHE_PREFIX + currentUsername);
        } catch (Exception e) {
            log.warn("Failed to delete suggestions cache for {}", currentUsername, e);
        }

        return nowFollowing;
    }

    @Override
    @Transactional(readOnly = true)
    public List<UserResponse> getPopularUserSuggestions(String currentUsername) {
        String cacheKey = SUGGESTION_CACHE_PREFIX + currentUsername;

        // 1. Try to fetch from Redis Cache
        try {
            Object cachedData = redisTemplate.opsForValue().get(cacheKey);
            if (cachedData != null) {
                log.info("Returning popular user suggestions for {} from Redis cache", currentUsername);
                return objectMapper.convertValue(cachedData, new TypeReference<List<UserResponse>>() {});
            }
        } catch (Exception e) {
            log.warn("Failed to fetch suggestions from Redis for {}. Fallback to DB.", currentUsername, e);
        }

        // 2. Fallback to Database
        log.info("Fetching popular user suggestions for {} from DB", currentUsername);

        User currentUser = userRepository.findByUsernameAndIsActiveTrue(currentUsername)
                .orElseThrow(() -> new NotFoundException("Current user not found"));

        List<User> topUsers = userRepository.findSuggestions(
                currentUser.getId(), 
                PageRequest.of(0, 5)
        );

        // 3. Map to UserResponse
        List<UserResponse> responses = topUsers.stream().map(u -> {
            UserResponse response = mapToUserResponse(u);
            response.setFollowing(false);
            return response;
        }).collect(Collectors.toList());

        // 4. Save to Redis Cache
        try {
            redisTemplate.opsForValue().set(cacheKey, responses, CACHE_TTL_MINUTES, TimeUnit.MINUTES);
            log.info("Saved popular user suggestions for {} to Redis cache", currentUsername);
        } catch (Exception e) {
            log.warn("Failed to save suggestions to Redis for {}", currentUsername, e);
        }

        return responses;
    }

    @Override
    @Transactional(readOnly = true)
    public Slice<UserResponse> getFollowers(String targetUsername, int page, int size) {
        if (!userRepository.existsByUsername(targetUsername)) {
            throw new IllegalArgumentException("User not found");
        }
        return followRepository.findFollowersByFollowingUsername(targetUsername, PageRequest.of(page, size))
                .map(this::mapToUserResponse);
    }

    @Override
    @Transactional(readOnly = true)
    public Slice<UserResponse> getFollowing(String targetUsername, int page, int size) {
        if (!userRepository.existsByUsername(targetUsername)) {
            throw new IllegalArgumentException("User not found");
        }
        return followRepository.findFollowingByFollowerUsername(targetUsername, PageRequest.of(page, size))
                .map(this::mapToUserResponse);
    }
}