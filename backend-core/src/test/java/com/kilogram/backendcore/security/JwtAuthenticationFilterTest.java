package com.kilogram.backendcore.security;

import com.kilogram.backendcore.entity.User;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JwtAuthenticationFilterTest {

    CustomUserDetailsService userDetailsService = mock(CustomUserDetailsService.class);
    JwtTokenProvider provider;
    JwtAuthenticationFilter filter;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.clearContext();
        provider = new JwtTokenProvider();
        ReflectionTestUtils.setField(provider, "jwtSecret", JwtTokenProviderTest.SECRET);
        ReflectionTestUtils.setField(provider, "jwtExpirationDate", 3_600_000L);
        provider.init();
        filter = new JwtAuthenticationFilter(new JwtAuthenticator(provider, userDetailsService));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    User user(boolean active, int tv) {
        return User.builder().id("u1").username("alice").password("x").displayName("Alice")
                .dob(LocalDate.of(2000, 1, 1)).isActive(active).tokenVersion(tv).build();
    }

    MockHttpServletRequest bearer(String token) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + token);
        return request;
    }

    @Test
    void activeUserWithMatchingVersionIsAuthenticated() throws Exception {
        when(userDetailsService.loadUserByUsername("alice")).thenReturn(user(true, 2));
        FilterChain chain = mock(FilterChain.class);
        MockHttpServletRequest request = bearer(provider.generateToken("alice", 2));
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, chain);

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        assertNotNull(auth);
        assertEquals("alice", auth.getName());
        verify(chain).doFilter(request, response);
    }

    @Test
    void deactivatedUserIsNotAuthenticated() throws Exception {
        when(userDetailsService.loadUserByUsername("alice")).thenReturn(user(false, 0));
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletRequest request = bearer(provider.generateToken("alice", 0));
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, chain);

        assertNull(SecurityContextHolder.getContext().getAuthentication());
        assertSame(request, chain.getRequest(), "filter chain must still be invoked");
    }

    @Test
    void staleTokenVersionIsNotAuthenticated() throws Exception {
        when(userDetailsService.loadUserByUsername("alice")).thenReturn(user(true, 1));
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletRequest request = bearer(provider.generateToken("alice", 0));

        filter.doFilter(request, new MockHttpServletResponse(), chain);

        assertNull(SecurityContextHolder.getContext().getAuthentication());
        assertNotNull(chain.getRequest());
    }

    @Test
    void unknownUserIsNotAuthenticatedAndChainContinues() throws Exception {
        when(userDetailsService.loadUserByUsername("alice")).thenThrow(new UsernameNotFoundException("x"));
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(bearer(provider.generateToken("alice", 0)), new MockHttpServletResponse(), chain);

        assertNull(SecurityContextHolder.getContext().getAuthentication());
        assertNotNull(chain.getRequest());
    }

    @Test
    void missingOrGarbageTokenIsNotAuthenticatedAndChainContinues() throws Exception {
        MockFilterChain chain1 = new MockFilterChain();
        filter.doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), chain1);
        MockFilterChain chain2 = new MockFilterChain();
        filter.doFilter(bearer("garbage"), new MockHttpServletResponse(), chain2);

        assertNull(SecurityContextHolder.getContext().getAuthentication());
        assertNotNull(chain1.getRequest());
        assertNotNull(chain2.getRequest());
    }
}
