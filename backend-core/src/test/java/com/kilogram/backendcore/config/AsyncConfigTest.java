package com.kilogram.backendcore.config;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AsyncConfigTest {

    private final AsyncConfig config = new AsyncConfig();

    @Test
    void imageCleanupExecutorHasPlannedSizing() {
        ThreadPoolTaskExecutor ex = (ThreadPoolTaskExecutor) config.imageCleanupExecutor();
        try {
            assertEquals(2, ex.getCorePoolSize());
            assertEquals(4, ex.getMaxPoolSize());
            assertEquals(1000, ex.getThreadPoolExecutor().getQueue().remainingCapacity());
            assertTrue(ex.getThreadNamePrefix().startsWith("image-cleanup"));
        } finally {
            ex.shutdown();
        }
    }

    @Test
    void notificationExecutorIsKept() {
        ThreadPoolTaskExecutor ex = (ThreadPoolTaskExecutor) config.notificationExecutor();
        try {
            assertEquals(5, ex.getCorePoolSize());
            assertEquals(20, ex.getMaxPoolSize());
        } finally {
            ex.shutdown();
        }
    }

    @Test
    void beanIsNamedForAsyncAnnotations() throws Exception {
        assertEquals("imageCleanupExecutor",
                AsyncConfig.class.getMethod("imageCleanupExecutor").getAnnotation(Bean.class).name()[0]);
    }
}
