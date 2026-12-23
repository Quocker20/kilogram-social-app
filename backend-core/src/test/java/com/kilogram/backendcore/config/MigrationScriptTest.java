package com.kilogram.backendcore.config;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MigrationScriptTest {

    @Test
    void v5AddsTokenVersionColumnWithDefaultZero() throws Exception {
        String sql = new String(new ClassPathResource("database/v5_security_hardening.sql")
                .getInputStream().readAllBytes(), StandardCharsets.UTF_8).toLowerCase();
        assertTrue(sql.contains("alter table users add column token_version int not null default 0"), sql);
    }

    private String v5() throws Exception {
        return new String(new ClassPathResource("database/v5_security_hardening.sql")
                .getInputStream().readAllBytes(), StandardCharsets.UTF_8).toLowerCase().replaceAll("\\s+", " ");
    }

    @Test
    void v5AddsGlobalPostsCreatedAtIndex() throws Exception {
        assertTrue(v5().contains("create index idx_posts_created_at on posts(created_at);"), v5());
    }

    @Test
    void v5AddsCoveringUserInteractionIndex() throws Exception {
        assertTrue(v5().contains(
                "create index idx_user_post_interaction on user_interactions(user_id, post_id, interaction_type);"), v5());
    }

    @Test
    void v5DoesNotRecreateIndexesThatAlreadyExist() throws Exception {
        String sql = v5();
        // present in v4_final_database.sql already
        assertFalse(sql.contains("idx_post_user_created"), sql);
        assertFalse(sql.contains("idx_user_interaction on"), sql);
        assertFalse(sql.contains("idx_notif_recipient_created"), sql);
    }

    @Test
    void v5DocumentsThatItMustRunOnlyOnce() throws Exception {
        assertTrue(v5().contains("run once"), v5());
    }
}
