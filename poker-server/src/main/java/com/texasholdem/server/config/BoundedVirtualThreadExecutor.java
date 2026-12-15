package com.texasholdem.server.config;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RunnableFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Virtual-thread-per-task {@link ExecutorService} with {@link Semaphore}-based concurrency
 * backpressure (ADR-009). Waiting for a permit parks the virtual thread instead of blocking
 * the caller thread (e.g., STOMP inbound thread or turn scheduler).
 */
public class BoundedVirtualThreadExecutor extends AbstractExecutorService {
    private final ExecutorService delegate;
    private final Semaphore permits;
    private final int maxConcurrency;

    public BoundedVirtualThreadExecutor(String threadNamePrefix, int maxConcurrency) {
        if (maxConcurrency <= 0) {
            throw new IllegalArgumentException("maxConcurrency must be positive, got: " + maxConcurrency);
        }
        this.maxConcurrency = maxConcurrency;
        this.permits = new Semaphore(maxConcurrency);
        this.delegate = Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual().name(threadNamePrefix, 1).factory());
    }

    @Override
    public void execute(Runnable command) {
        Objects.requireNonNull(command, "command");
        delegate.execute(() -> {
            try {
                permits.acquire();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                if (command instanceof RunnableFuture<?> futureTask) {
                    futureTask.cancel(false);
                }
                return;
            }
            try {
                command.run();
            } finally {
                permits.release();
            }
        });
    }

    public int getMaxConcurrency() {
        return maxConcurrency;
    }

    public int getAvailablePermits() {
        return permits.availablePermits();
    }

    public int getInFlightCount() {
        return maxConcurrency - permits.availablePermits();
    }

    @Override
    public void shutdown() {
        delegate.shutdown();
    }

    @Override
    public List<Runnable> shutdownNow() {
        return delegate.shutdownNow();
    }

    @Override
    public boolean isShutdown() {
        return delegate.isShutdown();
    }

    @Override
    public boolean isTerminated() {
        return delegate.isTerminated();
    }

    @Override
    public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
        return delegate.awaitTermination(timeout, unit);
    }
}
