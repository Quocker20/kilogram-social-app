package com.kilogram.backendcore.entity;

import jakarta.persistence.Column;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class UserTokenVersionTest {

    @Test
    void builderDefaultsTokenVersionToZero() {
        assertEquals(0, User.builder().build().getTokenVersion());
        assertEquals(0, new User().getTokenVersion());
    }

    @Test
    void tokenVersionIsMappedToNonNullTokenVersionColumn() throws Exception {
        Field f = User.class.getDeclaredField("tokenVersion");
        Column c = f.getAnnotation(Column.class);
        assertEquals("token_version", c.name());
        assertFalse(c.nullable());
    }

    @Test
    void setterWorks() {
        User u = new User();
        u.setTokenVersion(3);
        assertEquals(3, u.getTokenVersion());
    }
}
