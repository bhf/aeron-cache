package com.bhf.aeroncache.integration.chaos;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;

/**
 * Steady write load that remembers what the cache acknowledged. Every key is written once, so whatever
 * order writes were applied in, an acknowledged key must afterwards read back exactly its value. A write
 * without an acknowledgement may or may not have been applied and is never held against the cache.
 */
public final class WriteLoad implements AutoCloseable {

    private final CacheHttpClient client;
    private final long pauseNanos;
    private final List<Thread> threads = new ArrayList<>();
    private final Map<String, String> acknowledged = new ConcurrentHashMap<>();
    private final AtomicLong unacknowledged = new AtomicLong();

    private volatile boolean running = true;
    private long lastAckNanos = System.nanoTime();
    private long longestGapNanos;

    public WriteLoad(CacheHttpClient client, int writers, int writesPerSecond) {
        this.client = client;
        this.pauseNanos = TimeUnit.SECONDS.toNanos(1) * writers / writesPerSecond;
        for (int i = 0; i < writers; i++) {
            var writer = i;
            threads.add(Thread.ofPlatform().name("chaos-writer-" + i).daemon().start(() -> write(writer)));
        }
    }

    private void write(int writer) {
        for (long sequence = 0; running; sequence++) {
            var key = "w" + writer + "-" + sequence;
            var value = "value-of-" + key;
            if (client.put(key, value)) {
                acknowledged.put(key, value);
                recordAck();
            } else {
                unacknowledged.incrementAndGet();
            }
            LockSupport.parkNanos(pauseNanos);
        }
    }

    private synchronized void recordAck() {
        var now = System.nanoTime();
        longestGapNanos = Math.max(longestGapNanos, now - lastAckNanos);
        lastAckNanos = now;
    }

    /**
     * The longest stretch without any acknowledged write since the last call, counting one still in
     * progress. This is the write outage as clients saw it.
     */
    public synchronized Duration takeLongestGap() {
        var gap = Duration.ofNanos(Math.max(longestGapNanos, System.nanoTime() - lastAckNanos));
        longestGapNanos = 0;
        return gap;
    }

    public synchronized Duration sinceLastAck() {
        return Duration.ofNanos(System.nanoTime() - lastAckNanos);
    }

    public Map<String, String> acknowledged() {
        return acknowledged;
    }

    public long unacknowledged() {
        return unacknowledged.get();
    }

    @Override
    public void close() throws InterruptedException {
        running = false;
        for (var thread : threads) {
            thread.join();
        }
    }
}
