package com.texasholdem.server.room;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Scheme 2A Actor: dedicated JDK 21 virtual thread + {@link BlockingQueue} per room.
 * All room state mutations execute strictly serially on this room's virtual thread without locks.
 */
public class VirtualThreadRoomActor {
    private static final Logger log = LoggerFactory.getLogger(VirtualThreadRoomActor.class);
    private static final Runnable POISON_PILL = () -> {};

    private final String roomId;
    private final BlockingQueue<Runnable> mailbox = new LinkedBlockingQueue<>();
    private final AtomicBoolean stopped = new AtomicBoolean(false);
    private final AtomicBoolean terminated = new AtomicBoolean(false);
    private final Thread actorThread;

    public VirtualThreadRoomActor(String roomId) {
        this.roomId = roomId;
        this.actorThread = Thread.ofVirtual()
                .name("room-actor-" + roomId)
                .start(this::eventLoop);
    }

    private void eventLoop() {
        try {
            while (true) {
                try {
                    Runnable task = mailbox.take();
                    if (task == POISON_PILL) {
                        break;
                    }
                    task.run();
                } catch (InterruptedException e) {
                    if (stopped.get()) {
                        break;
                    }
                    Thread.currentThread().interrupt();
                    break;
                } catch (Throwable t) {
                    log.error("Unhandled error in VirtualThreadRoomActor for room {}", roomId, t);
                }
            }
        } finally {
            // Publish termination before final drain so concurrent ask() callers can never hang:
            // tasks enqueued before terminated=true are drained here; tasks enqueued after will
            // see terminated=true and remove themselves (or be completed if already polled).
            terminated.set(true);
            Runnable leftover;
            while ((leftover = mailbox.poll()) != null) {
                if (leftover != POISON_PILL) {
                    try {
                        leftover.run();
                    } catch (Throwable t) {
                        log.debug("Error draining leftover task for closed room {}: {}", roomId, t.getMessage());
                    }
                }
            }
        }
    }

    public boolean tell(Runnable command) {
        Objects.requireNonNull(command, "command");
        if (stopped.get() || terminated.get()) {
            return false;
        }
        if (Thread.currentThread() == actorThread) {
            command.run();
            return true;
        }
        if (!mailbox.offer(command)) {
            return false;
        }
        if (terminated.get() && mailbox.remove(command)) {
            return false;
        }
        return true;
    }

    public <T> T ask(Supplier<T> supplier, T fallbackWhenStopped) {
        Objects.requireNonNull(supplier, "supplier");
        if (Thread.currentThread() == actorThread) {
            return supplier.get();
        }
        if (stopped.get() || terminated.get()) {
            return fallbackWhenStopped;
        }
        CompletableFuture<T> future = new CompletableFuture<>();
        Runnable task = () -> {
            try {
                future.complete(supplier.get());
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
        };
        if (!mailbox.offer(task)) {
            return fallbackWhenStopped;
        }
        // Race-free termination guard: if eventLoop already set terminated=true and finished
        // draining, removing task succeeds and we return fallback immediately; if removal fails,
        // eventLoop has already polled task and will complete the future.
        if (terminated.get() && mailbox.remove(task)) {
            return fallbackWhenStopped;
        }
        try {
            return future.join();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException re) {
                throw re;
            }
            throw e;
        }
    }

    public void stop() {
        if (stopped.compareAndSet(false, true)) {
            mailbox.offer(POISON_PILL);
        }
    }

    public boolean isAlive() {
        return actorThread.isAlive();
    }
}
