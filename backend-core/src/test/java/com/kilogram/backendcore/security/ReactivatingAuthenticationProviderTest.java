package com.kilogram.backendcore.security;

import com.kilogram.backendcore.entity.User;
import com.kilogram.backendcore.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Guard: the login flow keeps reactivating deactivated accounts, but only after the password is verified. */
class ReactivatingAuthenticationProviderTest {

    CustomUserDetailsService userDetailsService = mock(CustomUserDetailsService.class);
    PasswordEncoder encoder = mock(PasswordEncoder.class);
    UserRepository userRepository = mock(UserRepository.class);
    ReactivatingAuthenticationProvider provider;
    User user;

    @BeforeEach
    void setUp() {
        user = User.builder().id("u1").username("alice").password("hash").displayName("Alice")
                .dob(LocalDate.of(2000, 1, 1)).isActive(false).build();
        when(userDetailsService.loadUserByUsername("alice")).thenReturn(user);
        provider = new ReactivatingAuthenticationProvider(userDetailsService, encoder, userRepository);
    }

    @Test
    void correctPasswordReactivatesInactiveAccount() {
        when(encoder.matches("pw", "hash")).thenReturn(true);

        provider.authenticate(new UsernamePasswordAuthenticationToken("alice", "pw"));

        assertTrue(user.isActive());
        verify(userRepository).save(user);
    }

    @Test
    void wrongPasswordDoesNotReactivate() {
        when(encoder.matches("bad", "hash")).thenReturn(false);

        assertThrows(BadCredentialsException.class,
                () -> provider.authenticate(new UsernamePasswordAuthenticationToken("alice", "bad")));

        assertFalse(user.isActive());
        verify(userRepository, never()).save(any());
    }
}
