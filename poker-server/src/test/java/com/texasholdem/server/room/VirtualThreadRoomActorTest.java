package com.texasholdem.server.room;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VirtualThreadRoomActorTest {

    @Test
    void executesCommandsSeriallyOnDedicatedVirtualThreadAndStopsCleanly() throws Exception {
        VirtualThreadRoomActor actor = new VirtualThreadRoomActor("room_test");
        AtomicInteger counter = new AtomicInteger(0);
        AtomicInteger concurrent = new AtomicInteger(0);
        AtomicInteger maxConcurrent = new AtomicInteger(0);
        List<Boolean> ranOnVirtual = new ArrayList<>();

        int total = 200;
        CountDownLatch done = new CountDownLatch(total);
        ExecutorService callers = Executors.newFixedThreadPool(8);
        try {
            for (int i = 0; i < total; i++) {
                callers.submit(() -> actor.tell(() -> {
                    int c = concurrent.incrementAndGet();
                    maxConcurrent.accumulateAndGet(c, Math::max);
                    ranOnVirtual.add(Thread.currentThread().isVirtual());
                    counter.incrementAndGet();
                    concurrent.decrementAndGet();
                    done.countDown();
                }));
            }
            assertTrue(done.await(5, TimeUnit.SECONDS));
            assertEquals(total, counter.get());
            assertEquals(1, maxConcurrent.get());
            assertTrue(ranOnVirtual.stream().allMatch(Boolean::booleanValue));

            assertEquals(42, actor.ask(() -> 42, -1));
            actor.stop();

            long deadline = System.currentTimeMillis() + 3000;
            while (actor.isAlive() && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }
            assertFalse(actor.isAlive());
            assertEquals(-1, actor.ask(() -> 42, -1));
        } finally {
            callers.shutdownNow();
            actor.stop();
        }
    }

    @Test
    void concurrentAskAndStopNeverDeadlocks() throws Exception {
        ExecutorService callers = Executors.newFixedThreadPool(8);
        try {
            for (int round = 0; round < 50; round++) {
                VirtualThreadRoomActor actor = new VirtualThreadRoomActor("room_race_" + round);
                List<Future<Integer>> futures = new ArrayList<>();
                for (int i = 0; i < 8; i++) {
                    futures.add(callers.submit(() -> actor.ask(() -> 1, -1)));
                }
                actor.stop();
                for (Future<Integer> f : futures) {
                    int result = f.get(5, TimeUnit.SECONDS);
                    assertTrue(result == 1 || result == -1);
                }
            }
        } finally {
            callers.shutdownNow();
        }
    }
}
