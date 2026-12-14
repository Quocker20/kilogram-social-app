package com.kilogram.backendcore.service;

import com.kilogram.backendcore.dto.request.ChangePasswordRequest;
import com.kilogram.backendcore.dto.request.LoginRequest;
import com.kilogram.backendcore.dto.response.AuthResponse;
import com.kilogram.backendcore.entity.User;
import com.kilogram.backendcore.exception.TooManyRequestsException;
import com.kilogram.backendcore.repository.FollowRepository;
import com.kilogram.backendcore.repository.UserRepository;
import com.kilogram.backendcore.security.JwtTokenProvider;
import com.kilogram.backendcore.security.LoginAttemptService;
import com.kilogram.backendcore.service.impl.UserServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.password.PasswordEncoder;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class UserServiceAuthTest {

    @Mock UserRepository userRepository;
    @Mock FollowRepository followRepository;
    @Mock PasswordEncoder passwordEncoder;
    @Mock JwtTokenProvider jwtTokenProvider;
    @Mock AuthenticationManager authenticationManager;
    @Mock ImageService imageService;
    @Mock RedisTemplate<String, Object> redisTemplate;
    @Mock ObjectMapper objectMapper;
    @Mock LoginAttemptService loginAttemptService;

    @InjectMocks UserServiceImpl service;

    User user;

    @BeforeEach
    void setUp() {
        user = User.builder().id("u1").username("alice").password("hash").displayName("Alice")
                .dob(LocalDate.of(2000, 1, 1)).isActive(true).tokenVersion(4).build();
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));
        when(jwtTokenProvider.generateToken(anyString(), anyInt())).thenReturn("jwt");
    }

    // ---- changePassword ----

    @Test
    void changePasswordBumpsTokenVersionAndIssuesFreshToken() {
        when(passwordEncoder.matches("old", "hash")).thenReturn(true);
        when(passwordEncoder.matches("newpass", "hash")).thenReturn(false);
        when(passwordEncoder.encode("newpass")).thenReturn("newhash");
        when(userRepository.findTokenVersionById("u1")).thenReturn(9); // DB value, not in-memory 4 + 1

        AuthResponse response = service.changePassword("alice",
                ChangePasswordRequest.builder().oldPassword("old").newPassword("newpass").build());

        InOrder order = inOrder(userRepository, jwtTokenProvider);
        order.verify(userRepository).incrementTokenVersion("u1");
        order.verify(userRepository).findTokenVersionById("u1");
        order.verify(jwtTokenProvider).generateToken("alice", 9);
        assertEquals("jwt", response.getAccessToken());
        assertEquals("newhash", user.getPassword());
    }

    @Test
    void concurrentPasswordChangesGetVersionsFromDatabaseNotInMemoryPlusOne() {
        when(passwordEncoder.matches("old", "hash")).thenReturn(true);
        when(passwordEncoder.matches("newpass", "hash")).thenReturn(false);
        when(passwordEncoder.encode("newpass")).thenReturn("newhash");
        // Both requests loaded a copy of the same stale entity (tokenVersion 4); the DB serialised the increments.
        User secondCopy = User.builder().id("u1").username("alice").password("hash").displayName("Alice")
                .dob(LocalDate.of(2000, 1, 1)).isActive(true).tokenVersion(4).build();
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user), Optional.of(secondCopy));
        when(userRepository.findTokenVersionById("u1")).thenReturn(5, 6);

        ChangePasswordRequest req = ChangePasswordRequest.builder().oldPassword("old").newPassword("newpass").build();
        service.changePassword("alice", req);
        service.changePassword("alice", req);

        InOrder order = inOrder(jwtTokenProvider);
        order.verify(jwtTokenProvider).generateToken("alice", 5);
        order.verify(jwtTokenProvider).generateToken("alice", 6);
        // in-memory "+1" would have issued version 5 twice
        verify(jwtTokenProvider, never()).generateToken(anyString(), eq(7));
    }

    @Test
    void changePasswordWithWrongOldPasswordDoesNotBumpVersion() {
        when(passwordEncoder.matches("bad", "hash")).thenReturn(false);

        assertThrows(IllegalArgumentException.class, () -> service.changePassword("alice",
                ChangePasswordRequest.builder().oldPassword("bad").newPassword("newpass").build()));

        verify(userRepository, never()).incrementTokenVersion(anyString());
    }

    // ---- deactivate ----

    @Test
    void deactivateInvalidatesAllTokens() {
        service.deactivateAccount("alice");

        verify(userRepository).incrementTokenVersion("u1");
        assertFalse(user.isActive());
    }

    // ---- login ----

    @Test
    void loginIsRejectedBeforeAuthenticationWhenLockedOut() {
        doThrow(new TooManyRequestsException(900)).when(loginAttemptService).checkAllowed("alice", "9.9.9.9");

        assertThrows(TooManyRequestsException.class,
                () -> service.loginUser(new LoginRequest("alice", "pw"), "9.9.9.9"));

        verifyNoInteractions(authenticationManager);
    }

    @Test
    void badCredentialsRecordFailureAndRethrow() {
        when(authenticationManager.authenticate(any())).thenThrow(new BadCredentialsException("bad"));

        assertThrows(BadCredentialsException.class,
                () -> service.loginUser(new LoginRequest("alice", "pw"), "9.9.9.9"));

        verify(loginAttemptService).onFailure("alice", "9.9.9.9");
        verify(loginAttemptService, never()).onSuccess(anyString());
    }

    @Test
    void successfulLoginResetsCounterAndEmbedsCurrentTokenVersion() {
        when(authenticationManager.authenticate(any()))
                .thenReturn(new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities()));

        AuthResponse response = service.loginUser(new LoginRequest("alice", "pw"), "9.9.9.9");

        InOrder order = inOrder(loginAttemptService, authenticationManager);
        order.verify(loginAttemptService).checkAllowed("alice", "9.9.9.9");
        order.verify(authenticationManager).authenticate(any());
        order.verify(loginAttemptService).onSuccess("alice");
        verify(jwtTokenProvider).generateToken("alice", 4);
        assertEquals("jwt", response.getAccessToken());
    }
}
