package com.kilogram.backendcore.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Verifies the new WP-0 keys exist in application.yml with working defaults (no env required). */
class ApplicationYmlTest {

    private StandardEnvironment load() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));
        Map<String, Object> map = new HashMap<>();
        yaml.getObject().forEach((k, v) -> map.put(k.toString(), v));
        StandardEnvironment env = new StandardEnvironment();
        // Drop system/env sources so the env defaults are really exercised.
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        env.getPropertySources().addFirst(new MapPropertySource("yml", map));
        return env;
    }

    @Test
    void aiServiceKeysHaveDefaults() {
        StandardEnvironment env = load();
        assertEquals("http://localhost:8001", env.getProperty("app.ai-service.url"));
        assertEquals("", env.getProperty("app.ai-service.token"));
        assertEquals(500, env.getProperty("app.ai-service.connect-timeout-ms", Integer.class));
        assertEquals(2000, env.getProperty("app.ai-service.read-timeout-ms", Integer.class));
    }

    @Test
    void loginLockoutKeysHaveDefaults() {
        StandardEnvironment env = load();
        assertEquals(5, env.getProperty("app.security.login.max-failures-per-user", Integer.class));
        assertEquals(20, env.getProperty("app.security.login.max-failures-per-ip", Integer.class));
        assertEquals(15, env.getProperty("app.security.login.window-minutes", Integer.class));
        assertEquals(15, env.getProperty("app.security.login.lock-minutes", Integer.class));
    }

    @Test
    void sqlLoggingIsOffByDefaultButOverridable() {
        assertEquals(false, load().getProperty("spring.jpa.show-sql", Boolean.class));
        StandardEnvironment env = load();
        env.getPropertySources().addFirst(new MapPropertySource("override", Map.of("JPA_SHOW_SQL", "true")));
        assertEquals(true, env.getProperty("spring.jpa.show-sql", Boolean.class));
    }

    @Test
    void hibernateBatchingIsEnabled() {
        StandardEnvironment env = load();
        assertEquals(50, env.getProperty("spring.jpa.properties.hibernate.jdbc.batch_size", Integer.class));
        assertEquals(true, env.getProperty("spring.jpa.properties.hibernate.order_inserts", Boolean.class));
        assertEquals(true, env.getProperty("spring.jpa.properties.hibernate.order_updates", Boolean.class));
        // already relied upon to batch lazy loads (notification thumbnails, comment authors, ...)
        assertEquals(100, env.getProperty("spring.jpa.properties.hibernate.default_batch_fetch_size", Integer.class));
    }

    @Test
    void hikariPoolIsBoundedAndOverridable() {
        StandardEnvironment env = load();
        assertEquals(20, env.getProperty("spring.datasource.hikari.maximum-pool-size", Integer.class));
        assertEquals(10000, env.getProperty("spring.datasource.hikari.connection-timeout", Integer.class));
        env.getPropertySources().addFirst(new MapPropertySource("override", Map.of("DB_POOL_SIZE", "40")));
        assertEquals(40, env.getProperty("spring.datasource.hikari.maximum-pool-size", Integer.class));
    }

    /** Lockout keys on getRemoteAddr(): behind a proxy deployers opt in to forwarded headers explicitly. */
    @Test
    void forwardHeadersStrategyDefaultsToNoneAndIsOverridable() {
        StandardEnvironment env = load();
        assertEquals("none", env.getProperty("server.forward-headers-strategy"));
        env.getPropertySources().addFirst(new MapPropertySource("override", Map.of("FORWARD_HEADERS_STRATEGY", "native")));
        assertEquals("native", env.getProperty("server.forward-headers-strategy"));
    }

    @Test
    void redisPasswordDefaultsToEmpty() {
        assertEquals("", load().getProperty("spring.data.redis.password"));
    }
}
