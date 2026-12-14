package com.kilogram.backendcore.service;

import com.kilogram.backendcore.entity.Post;
import com.kilogram.backendcore.entity.User;
import com.kilogram.backendcore.exception.NotFoundException;
import com.kilogram.backendcore.repository.PostRepository;
import com.kilogram.backendcore.repository.UserRepository;
import com.kilogram.backendcore.service.ai.AiRecommendationClient;
import com.kilogram.backendcore.service.impl.PostServiceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.mockito.Spy;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PostServiceReadTest {

    @Mock PostRepository postRepository;
    @Mock UserRepository userRepository;
    @Mock AiRecommendationClient aiRecommendationClient;
    @Spy TransactionTemplate transactionTemplate = new TransactionTemplate(mock(PlatformTransactionManager.class));
    @InjectMocks PostServiceImpl service;

    @Test
    void postsOfUnknownUserAreNotFound() {
        when(userRepository.findByUsernameAndIsActiveTrue("ghost")).thenReturn(Optional.empty());

        assertThrows(NotFoundException.class, () -> service.getUserPosts("alice", "ghost", 0, 10));
    }

    @Test
    void exploreFallsBackToAllTimePopularWhenNothingRecent() {
        User alice = User.builder().id("a").username("alice").password("x").build();
        User bob = User.builder().id("b").username("bob").password("x").build();
        Post old = Post.builder().id("p1").user(bob).content("old").build();
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(alice));
        when(aiRecommendationClient.fetchExploreIds("a", 5)).thenReturn(Optional.empty());
        when(postRepository.findRecentPopular(any(LocalDateTime.class), any()))
                .thenReturn(List.of())
                .thenReturn(List.of(old));

        assertEquals(1, service.getExploreFeed("alice", 5).size());
    }
}
