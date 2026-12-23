package com.kilogram.backendcore.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;

@Configuration
public class CorsConfig {

    @Bean
    public CorsFilter corsFilter(@Value("${app.cors.allowed-origins:http://localhost:5173}") String[] allowedOrigins) {
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        CorsConfiguration config = new CorsConfiguration();
        
        // Allow Vite frontend to send requests and include credentials
        config.setAllowCredentials(true);
        for (String origin : allowedOrigins) {
            config.addAllowedOrigin(origin);
        }
        
        // Allow all headers and HTTP methods (GET, POST, PUT, DELETE, OPTIONS)
        config.addAllowedHeader("*");
        config.addAllowedMethod("*");
        
        // Apply this configuration to all API endpoints and WebSocket endpoint
        source.registerCorsConfiguration("/**", config);
        source.registerCorsConfiguration("/ws/**", config);
        return new CorsFilter(source);
    }
}
