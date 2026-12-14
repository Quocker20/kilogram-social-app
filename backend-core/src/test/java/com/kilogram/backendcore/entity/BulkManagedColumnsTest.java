package com.kilogram.backendcore.entity;

import jakarta.persistence.Column;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;

/** Columns changed only by bulk queries must never be rewritten from a (possibly stale) entity. */
class BulkManagedColumnsTest {

    private static void assertNotUpdatable(Class<?> type, String field) throws Exception {
        Column column = type.getDeclaredField(field).getAnnotation(Column.class);
        assertFalse(column.updatable(), type.getSimpleName() + "." + field + " must be updatable = false");
    }

    @Test
    void userCountersAndTokenVersion() throws Exception {
        assertNotUpdatable(User.class, "numOfFollowers");
        assertNotUpdatable(User.class, "numOfFollowing");
        assertNotUpdatable(User.class, "tokenVersion");
    }

    @Test
    void postCounters() throws Exception {
        assertNotUpdatable(Post.class, "likeCount");
        assertNotUpdatable(Post.class, "commentCount");
    }
}
