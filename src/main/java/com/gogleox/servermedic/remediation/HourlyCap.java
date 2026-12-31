package com.gogleox.servermedic.remediation;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;

/** Counts removals over the last hour. Uses the monotonic clock, so changing the time can't reset it. */
final class HourlyCap {
    private static final long HOUR = Duration.ofHours(1).toNanos();

    private record Use(long at, int count) {
    }

    private final Deque<Use> uses = new ArrayDeque<>();

    /** @param at when they were removed, not before the uses added earlier */
    void add(long at, int count) {
        if (count > 0) {
            uses.addLast(new Use(at, count));
        }
    }

    int used(long now) {
        while (!uses.isEmpty() && now - uses.peekFirst().at() >= HOUR) {
            uses.removeFirst();
        }
        return (int) Math.min(Integer.MAX_VALUE, uses.stream().mapToLong(Use::count).sum());
    }
}
