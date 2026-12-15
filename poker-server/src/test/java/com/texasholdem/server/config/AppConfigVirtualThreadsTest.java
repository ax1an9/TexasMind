package com.texasholdem.server.config;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
    void usesBoundedVirtualThreadsWhenEnabled() throws Exception {
        AppConfig config = new AppConfig();
        ReflectionTestUtils.setField(config, "virtualThreadsEnabled", true);
        ReflectionTestUtils.setField(config, "virtualThreadAiMaxConcurrency", 2);
        ReflectionTestUtils.setField(config, "virtualThreadIoMaxConcurrency", 3);

        ExecutorService ai = config.aiExecutor();
        ExecutorService io = config.ioExecutor();
        try {
            BoundedVirtualThreadExecutor boundedAi = assertInstanceOf(BoundedVirtualThreadExecutor.class, ai);
            BoundedVirtualThreadExecutor boundedIo = assertInstanceOf(BoundedVirtualThreadExecutor.class, io);
            assertEquals(2, boundedAi.getMaxConcurrency());
            assertEquals(3, boundedIo.getMaxConcurrency());

            assertTrue(ai.submit(() -> Thread.currentThread().isVirtual()).get(5, TimeUnit.SECONDS));
            assertTrue(io.submit(() -> Thread.currentThread().isVirtual()).get(5, TimeUnit.SECONDS));
        } finally {
            config.cleanup();
        }
    }

    @Test
    void boundedVirtualThreadExecutorEnforcesSemaphoreLimit() throws Exception {
        BoundedVirtualThreadExecutor executor = new BoundedVirtualThreadExecutor("test-vt-", 2);
        AtomicInteger active = new AtomicInteger(0);
        AtomicInteger maxObserved = new AtomicInteger(0);
        CountDownLatch twoEntered = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                futures.add(executor.submit(() -> {
                    int current = active.incrementAndGet();
                    maxObserved.accumulateAndGet(current, Math::max);
                    twoEntered.countDown();
                    try {
                        release.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        active.decrementAndGet();
                    }
                }));
            }
            assertTrue(twoEntered.await(5, TimeUnit.SECONDS));
            assertEquals(0, executor.getAvailablePermits());
            assertEquals(2, executor.getInFlightCount());
            assertTrue(maxObserved.get() <= 2);

            release.countDown();
            for (Future<?> f : futures) {
                f.get(5, TimeUnit.SECONDS);
            }
            assertEquals(2, executor.getAvailablePermits());
            assertEquals(0, executor.getInFlightCount());
            assertTrue(maxObserved.get() <= 2);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void allowsUnboundedVirtualThreadsWhenLimitIsZero() throws Exception {
        AppConfig config = new AppConfig();
        ReflectionTestUtils.setField(config, "virtualThreadsEnabled", true);
        ReflectionTestUtils.setField(config, "virtualThreadAiMaxConcurrency", 0);
        ReflectionTestUtils.setField(config, "virtualThreadIoMaxConcurrency", 0);

        ExecutorService ai = config.aiExecutor();
        ExecutorService io = config.ioExecutor();
        try {
            assertFalse(ai instanceof BoundedVirtualThreadExecutor);
            assertFalse(io instanceof BoundedVirtualThreadExecutor);
            assertTrue(ai.submit(() -> Thread.currentThread().isVirtual()).get(5, TimeUnit.SECONDS));
            assertTrue(io.submit(() -> Thread.currentThread().isVirtual()).get(5, TimeUnit.SECONDS));
        } finally {
            config.cleanup();
        }
    }

    @Test
    void shutdownNowCancelsQueuedSubmitFuturesInsteadOfHanging() throws Exception {
        BoundedVirtualThreadExecutor executor = new BoundedVirtualThreadExecutor("cancel-vt-", 1);
        CountDownLatch holderEntered = new CountDownLatch(1);
        CountDownLatch releaseHolder = new CountDownLatch(1);
        try {
            executor.submit(() -> {
                holderEntered.countDown();
                try {
                    releaseHolder.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(holderEntered.await(5, TimeUnit.SECONDS));

            Future<String> queued = executor.submit(() -> "never");
            // Give the queued virtual thread a moment to park on Semaphore.acquire()
            Thread.sleep(50);
            executor.shutdownNow();

            assertThrows(CancellationException.class, () -> queued.get(5, TimeUnit.SECONDS));
        } finally {
            releaseHolder.countDown();
            executor.shutdownNow();
        }
    }
}
