package com.gogleox.servermedic.storage;

import com.gogleox.servermedic.log.EventLog;

import java.time.Duration;

/** Remembers whether writing a file works, and spaces out new tries while it doesn't. */
public final class Attempts {
    private static final long FIRST_RETRY = Duration.ofSeconds(5).toNanos();
    private static final long LONGEST_RETRY = Duration.ofMinutes(5).toNanos();

    private final String file;
    private String blocked;
    private String failure;
    private long delay;
    private long retryAt;

    public Attempts(String file) {
        this.file = file;
    }

    /** Stops all writing for this run, to keep a file that could not be read. */
    public void block(String reason) {
        blocked = reason;
        EventLog.warn("storage_off", "file", file, "reason", reason);
    }

    public boolean blocked() {
        return blocked != null;
    }

    public boolean ready(long now) {
        return blocked == null && (failure == null || now - retryAt >= 0);
    }

    /** Why the file isn't being saved right now, or null if all is well. */
    public String problem() {
        return blocked != null ? blocked : failure;
    }

    public void succeeded() {
        if (failure != null) {
            EventLog.info("storage_recovered", "file", file);
        }
        failure = null;
        delay = 0;
    }

    public void failed(String reason, long now) {
        if (failure == null) {
            EventLog.warn("storage_failed", "file", file, "reason", reason);
        }
        failure = reason;
        delay = delay == 0 ? FIRST_RETRY : Math.min(LONGEST_RETRY, delay * 2);
        retryAt = now + delay;
    }
}
