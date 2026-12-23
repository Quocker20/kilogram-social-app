package com.kilogram.backendcore.service;

import com.kilogram.backendcore.entity.User;
import com.kilogram.backendcore.repository.UserRepository;
import com.kilogram.backendcore.service.impl.UserServiceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** WP-B (C4): user search must be bounded to the top 20. */
@ExtendWith(MockitoExtension.class)
class UserSearchTest {

    @Mock UserRepository userRepository;
    @InjectMocks UserServiceImpl service;

    @Test
    void searchIsBoundedToTop20() {
        User u = User.builder().username("alice").displayName("Alice").build();
        when(userRepository.searchActiveUsersByKeyword(eq("ali"), any(Pageable.class))).thenReturn(List.of(u));

        assertEquals(1, service.searchUsers("  ali ").size());

        ArgumentCaptor<Pageable> cap = ArgumentCaptor.forClass(Pageable.class);
        verify(userRepository).searchActiveUsersByKeyword(eq("ali"), cap.capture());
        assertEquals(0, cap.getValue().getPageNumber());
        assertEquals(20, cap.getValue().getPageSize());
    }

    @Test
    void blankKeywordSkipsRepository() {
        assertEquals(0, service.searchUsers("   ").size());
        verifyNoInteractions(userRepository);
    }
}
