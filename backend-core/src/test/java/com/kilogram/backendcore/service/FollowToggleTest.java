package com.kilogram.backendcore.service;

import com.kilogram.backendcore.entity.User;
import com.kilogram.backendcore.exception.NotFoundException;
import com.kilogram.backendcore.repository.FollowRepository;
import com.kilogram.backendcore.repository.UserRepository;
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

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class FollowToggleTest {

    @Mock UserRepository userRepository;
    @Mock FollowRepository followRepository;
    @Mock RedisTemplate<String, Object> redisTemplate;
    @InjectMocks UserServiceImpl service;

    @BeforeEach
    void setUp() {
        User alice = User.builder().id("u-alice").username("alice").build();
        User bob = User.builder().id("u-bob").username("bob").build();
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(alice));
        when(userRepository.findByUsernameAndIsActiveTrue("bob")).thenReturn(Optional.of(bob));
    }

    @Test
    void alreadyFollowing_deleteRowChanged_decrementsBothCounters_returnsFalse() {
        when(followRepository.deleteFollow("u-alice", "u-bob")).thenReturn(1);

        assertFalse(service.toggleFollow("alice", "bob"));

        verify(userRepository).decrementFollowingCount("u-alice");
        verify(userRepository).decrementFollowerCount("u-bob");
        verify(followRepository, never()).insertIgnore(any(), any());
    }

    @Test
    void notFollowing_insertChanged_incrementsBothCounters_returnsTrue() {
        when(followRepository.deleteFollow("u-alice", "u-bob")).thenReturn(0);
        when(followRepository.insertIgnore("u-alice", "u-bob")).thenReturn(1);

        assertTrue(service.toggleFollow("alice", "bob"));

        verify(userRepository).incrementFollowingCount("u-alice");
        verify(userRepository).incrementFollowerCount("u-bob");
    }

    @Test
    void raceLost_insertIgnoreZero_returnsTrueWithoutCounting() {
        when(followRepository.deleteFollow("u-alice", "u-bob")).thenReturn(0);
        when(followRepository.insertIgnore("u-alice", "u-bob")).thenReturn(0);

        assertTrue(service.toggleFollow("alice", "bob"));

        verify(userRepository, never()).incrementFollowingCount(any());
        verify(userRepository, never()).incrementFollowerCount(any());
    }

    @Test
    void unfollow_locksUserPairBeforeDeletingFollow() {
        when(followRepository.deleteFollow("u-alice", "u-bob")).thenReturn(1);

        service.toggleFollow("alice", "bob");

        InOrder order = inOrder(userRepository, followRepository);
        order.verify(userRepository).lockPair("u-alice", "u-bob");
        order.verify(followRepository).deleteFollow("u-alice", "u-bob");
        order.verify(userRepository).decrementFollowingCount("u-alice");
    }

    @Test
    void follow_locksUserPairBeforeInsert() {
        when(followRepository.deleteFollow("u-alice", "u-bob")).thenReturn(0);
        when(followRepository.insertIgnore("u-alice", "u-bob")).thenReturn(1);

        service.toggleFollow("alice", "bob");

        InOrder order = inOrder(userRepository, followRepository);
        order.verify(userRepository).lockPair("u-alice", "u-bob");
        order.verify(followRepository).deleteFollow("u-alice", "u-bob");
        order.verify(followRepository).insertIgnore("u-alice", "u-bob");
        order.verify(userRepository).incrementFollowingCount("u-alice");
    }

    @Test
    void targetMissingOrInactive_throwsNotFound() {
        when(userRepository.findByUsernameAndIsActiveTrue("ghost")).thenReturn(Optional.empty());

        assertThrows(NotFoundException.class, () -> service.toggleFollow("alice", "ghost"));

        verify(followRepository, never()).insertIgnore(any(), any());
        verify(followRepository, never()).deleteFollow(any(), any());
        verify(userRepository, never()).lockPair(any(), any());
    }

    @Test
    void followSelf_staysIllegalArgument() {
        assertThrows(IllegalArgumentException.class, () -> service.toggleFollow("alice", "alice"));
    }

    @Test
    void getUserProfile_unknownUser_throwsNotFound() {
        when(userRepository.findByUsernameAndIsActiveTrue("ghost")).thenReturn(Optional.empty());

        assertThrows(NotFoundException.class, () -> service.getUserProfile("alice", "ghost"));
    }
}
