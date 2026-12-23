package com.kilogram.backendcore.service;

import com.kilogram.backendcore.dto.response.UserResponse;
import com.kilogram.backendcore.entity.User;
import com.kilogram.backendcore.repository.FollowRepository;
import com.kilogram.backendcore.repository.UserRepository;
import com.kilogram.backendcore.service.impl.UserServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** P9: the "am I following" flag must use a cheap EXISTS check instead of loading the Follow entity. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class UserProfileFollowTest {

    @Mock UserRepository userRepository;
    @Mock FollowRepository followRepository;
    @InjectMocks UserServiceImpl service;

    User alice;
    User bob;

    @BeforeEach
    void setUp() {
        alice = User.builder().id("a").username("alice").displayName("Alice").build();
        bob = User.builder().id("b").username("bob").displayName("Bob").numOfFollowers(3).numOfFollowing(2).build();
        when(userRepository.findByUsernameAndIsActiveTrue("bob")).thenReturn(Optional.of(bob));
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(alice));
    }

    @Test
    void followingFlagComesFromExistsQuery() {
        when(followRepository.existsByFollowerIdAndFollowingId("a", "b")).thenReturn(true);

        UserResponse r = service.getUserProfile("alice", "bob");

        assertTrue(r.isFollowing());
        assertEquals("bob", r.getUsername());
        assertEquals(3, r.getNumOfFollowers());
        assertEquals(2, r.getNumOfFollowing());
        verify(followRepository, never()).findByFollowerAndFollowing(alice, bob);
    }

    @Test
    void notFollowingWhenExistsIsFalse() {
        when(followRepository.existsByFollowerIdAndFollowingId("a", "b")).thenReturn(false);

        assertFalse(service.getUserProfile("alice", "bob").isFollowing());
        verify(followRepository, never()).findByFollowerAndFollowing(alice, bob);
    }

    @Test
    void ownProfileSkipsFollowCheck() {
        when(userRepository.findByUsernameAndIsActiveTrue("alice")).thenReturn(Optional.of(alice));

        assertFalse(service.getUserProfile("alice", "alice").isFollowing());
        verify(followRepository, never()).existsByFollowerIdAndFollowingId("a", "a");
    }
}
