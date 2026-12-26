package com.gogleox.servermedic.log;

import java.util.function.LongSupplier;

/** Remembers the last internal failure and keeps a repeating one from filling the server log. */
public final class FailureLog {
    private static final long REPEAT_NANOS = 300_000_000_000L;

    private final LongSupplier clock;
    private long count;
    private String last;
    private long lastAt;
    private long loggedAt;

    public FailureLog(LongSupplier clock) {
        this.clock = clock;
    }

    /** @return true if this one was written to the log */
    public boolean record(RuntimeException e) {
        long now = clock.getAsLong();
        String name = e.getClass().getSimpleName();
        boolean log = !name.equals(last) || now - loggedAt >= REPEAT_NANOS;
        count++;
        last = name;
        lastAt = now;
        if (log) {
            loggedAt = now;
            StackTraceElement[] trace = e.getStackTrace();
            EventLog.warn("internal_failure", "type", name, "detail", e.getMessage(),
                    "at", trace.length == 0 ? "unknown" : trace[0], "total", count);
        }
        return log;
    }

    public long count() {
        return count;
    }

    /** The kind of the last failure, or null if there was none. */
    public String last() {
        return last;
    }

    public long lastAgeNanos() {
        return clock.getAsLong() - lastAt;
    }
}
