package com.gogleox.servermedic.storage;

import com.gogleox.servermedic.log.EventLog;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Supplier;

/**
 * A file that is always rewritten as a whole. Only the newest version waits to be written, so a slow
 * or full disk can't pile up work. Used on the server thread, which never waits for the disk.
 */
public final class SnapshotFile {
    private static final long FIRST_RETRY = Duration.ofSeconds(5).toNanos();
    private static final long LONGEST_RETRY = Duration.ofMinutes(5).toNanos();

    private final Path file;
    private final Executor disk;
    private Supplier<byte[]> waiting;
    private Supplier<byte[]> writing;
    /** Set by the disk thread when a write ends. Empty text means it worked. */
    private volatile String outcome;

    private String blocked;
    private String failure;
    private long retryDelay;
    private long retryAt;

    public SnapshotFile(Path file, Executor disk) {
        this.file = file;
        this.disk = disk;
    }

    /** Stops all writing for this run, to keep a file that could not be read. */
    public void block(String reason) {
        blocked = reason;
        EventLog.warn("storage_off", "file", file.getFileName(), "reason", reason);
    }

    /** Why the file isn't being saved right now, or null if all is well. */
    public String problem() {
        return blocked != null ? blocked : failure;
    }

    /** @param content builds the bytes on the disk thread, so it must only use values that don't change */
    public void save(Supplier<byte[]> content, long now) {
        if (blocked == null) {
            waiting = content;
            update(now);
        }
    }

    /** Takes in the result of the last write and starts the next one if it is due. */
    public void update(long now) {
        finishWrite(now);
        if (waiting == null || writing != null || failure != null && now - retryAt < 0) {
            return;
        }
        Supplier<byte[]> next = waiting;
        waiting = null;
        writing = next;
        try {
            disk.execute(() -> outcome = write(next));
        } catch (RejectedExecutionException e) {
            outcome = "too much waiting to be written";
        }
    }

    private void finishWrite(long now) {
        String result = outcome;
        if (writing == null || result == null) {
            return;
        }
        outcome = null;
        if (result.isEmpty()) {
            if (failure != null) {
                EventLog.info("storage_recovered", "file", file.getFileName());
            }
            failure = null;
            retryDelay = 0;
        } else {
            if (failure == null) {
                EventLog.warn("storage_failed", "file", file.getFileName(), "reason", result);
            }
            failure = result;
            retryDelay = retryDelay == 0 ? FIRST_RETRY : Math.min(LONGEST_RETRY, retryDelay * 2);
            retryAt = now + retryDelay;
            if (waiting == null) {
                waiting = writing;
            }
        }
        writing = null;
    }

    /** Writes whatever is left. Call only after the disk thread has finished. */
    public void finish(long now) {
        finishWrite(now);
        if (waiting != null) {
            String result = write(waiting);
            waiting = null;
            if (!result.isEmpty()) {
                EventLog.warn("storage_failed", "file", file.getFileName(), "reason", result);
            }
        }
    }

    private String write(Supplier<byte[]> content) {
        try {
            LocalFiles.replace(file, content.get());
            return "";
        } catch (IOException | RuntimeException e) {
            return describe(e);
        }
    }

    /** Says what went wrong without the full path that most file errors carry. */
    public static String describe(Exception e) {
        if (e instanceof FileSystemException file) {
            String reason = file.getReason();
            return e.getClass().getSimpleName() + (reason == null ? "" : ", " + reason);
        }
        return e.getClass() == IOException.class ? e.getMessage() : e.getClass().getSimpleName();
    }
}
