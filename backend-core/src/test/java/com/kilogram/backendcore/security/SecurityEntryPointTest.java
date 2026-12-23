package com.kilogram.backendcore.security;

import com.kilogram.backendcore.config.SecurityConfig;
import com.kilogram.backendcore.controller.PostController;
import com.kilogram.backendcore.repository.UserRepository;
import com.kilogram.backendcore.service.PostService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The frontend's axios interceptor only logs out on 401, so unauthenticated requests must not get 403. */
@WebMvcTest(PostController.class)
@Import({SecurityConfig.class, JwtAuthenticationFilter.class, JsonSecurityErrorHandler.class})
class SecurityEntryPointTest {

    @Autowired MockMvc mockMvc;

    @MockitoBean PostService postService;
    @MockitoBean JwtAuthenticator jwtAuthenticator;
    @MockitoBean CustomUserDetailsService customUserDetailsService;
    @MockitoBean UserRepository userRepository;

    @Test
    void unauthenticatedRequestGets401Json() throws Exception {
        mockMvc.perform(get("/api/posts/feed"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.error").value("Unauthorized"));
    }
}
