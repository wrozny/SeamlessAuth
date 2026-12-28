package seamlessauth.core;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/** Sliding-window counter per key. A limit of 0 turns it off. */
public final class AttemptLimiter {
    private final int limit;
    private final long windowNanos;
    private final LongSupplier clock;
    private final Map<String, Deque<Long>> events = new HashMap<>();

    public AttemptLimiter(int limit, long windowNanos, LongSupplier clock) {
        this.limit = limit;
        this.windowNanos = windowNanos;
        this.clock = clock;
    }

    public synchronized boolean isBlocked(String key) {
        if (limit == 0) {
            return false;
        }
        expire();
        Deque<Long> times = events.get(key);
        return times != null && times.size() >= limit;
    }

    public synchronized void record(String key) {
        if (limit != 0) {
            expire();
            events.computeIfAbsent(key, k -> new ArrayDeque<>()).addLast(clock.getAsLong());
        }
    }

    public synchronized void clear(String key) {
        events.remove(key);
    }

    private void expire() {
        long now = clock.getAsLong();
        events.values().removeIf(times -> {
            while (!times.isEmpty() && now - times.peekFirst() > windowNanos) {
                times.removeFirst();
            }
            return times.isEmpty();
        });
    }
}
