package com.texasholdem.server.config;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AppConfigVirtualThreadsTest {

    @Test
    void usesPlatformThreadsByDefault() throws Exception {
        AppConfig config = new AppConfig();
        ReflectionTestUtils.setField(config, "virtualThreadsEnabled", false);

        ExecutorService ai = config.aiExecutor();
        ExecutorService io = config.ioExecutor();
        try {
            assertFalse(ai.submit(() -> Thread.currentThread().isVirtual()).get(5, TimeUnit.SECONDS));
            assertFalse(io.submit(() -> Thread.currentThread().isVirtual()).get(5, TimeUnit.SECONDS));
        } finally {
            config.cleanup();
        }
    }

    @Test
    void usesVirtualThreadsWhenEnabled() throws Exception {
        AppConfig config = new AppConfig();
        ReflectionTestUtils.setField(config, "virtualThreadsEnabled", true);

        ExecutorService ai = config.aiExecutor();
        ExecutorService io = config.ioExecutor();
        try {
            assertTrue(ai.submit(() -> Thread.currentThread().isVirtual()).get(5, TimeUnit.SECONDS));
            assertTrue(io.submit(() -> Thread.currentThread().isVirtual()).get(5, TimeUnit.SECONDS));
        } finally {
            config.cleanup();
        }
    }
}
