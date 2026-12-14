package com.kilogram.backendcore.entity;

import jakarta.persistence.Table;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Entity @Index declarations mirror database/v5_security_hardening.sql (ddl-auto=none, documentation + schema tools). */
class EntityIndexDeclarationTest {

    private static boolean declares(Class<?> entity, String name, String columnList) {
        return Arrays.stream(entity.getAnnotation(Table.class).indexes())
                .anyMatch(i -> i.name().equals(name) && i.columnList().replace(" ", "").equals(columnList.replace(" ", "")));
    }

    @Test
    void postDeclaresGlobalCreatedAtIndex() {
        assertTrue(declares(Post.class, "idx_posts_created_at", "created_at"));
        assertTrue(declares(Post.class, "idx_post_user_created", "user_id, created_at DESC")); // untouched
    }

    @Test
    void userInteractionDeclaresCoveringIndex() {
        assertTrue(declares(UserInteraction.class, "idx_user_post_interaction", "user_id, post_id, interaction_type"));
        assertTrue(declares(UserInteraction.class, "idx_user_interaction", "user_id, interaction_type")); // untouched
    }
}
