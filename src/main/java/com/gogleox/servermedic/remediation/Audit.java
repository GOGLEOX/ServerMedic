package com.gogleox.servermedic.remediation;

import com.gogleox.servermedic.log.EventLog;
import com.gogleox.servermedic.storage.Attempts;
import com.gogleox.servermedic.storage.SnapshotFile;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/**
 * The server thread's side of the audit log. It hands lines to the disk thread and hears back in
 * {@link #update} whether they are safely stored.
 */
final class Audit {
    /** Results that can't be saved wait in memory, but not without end. */
    private static final int MAX_WAITING = 200;

    /** @param done for an intent, told null once it is stored or else what went wrong. Null for the rest */
    private record Line(JsonObject json, Consumer<String> done) {
    }

    private final AuditFile file;
    private final Executor disk;
    private final Attempts attempts = new Attempts("audit");
    private final Queue<Runnable> results = new ConcurrentLinkedQueue<>();
    private final Deque<Line> waiting = new ArrayDeque<>();
    private List<Line> writing = List.of();
    private boolean busy;
    private volatile int newestFile;

    Audit(AuditFile file, Executor disk, int newestFile) {
        this.file = file;
        this.disk = disk;
        this.newestFile = newestFile;
    }

    /** Stores the start of an operation. If that fails, it is forgotten and not tried again. */
    void intent(JsonObject line, long now, Consumer<String> done) {
        waiting.add(new Line(line, done));
        write(now);
    }

    /** Stores anything else, trying again for as long as it takes. */
    void record(JsonObject line, long now) {
        if (waiting.size() >= MAX_WAITING) {
            EventLog.warn("audit_lost", "line", waiting.pollFirst().json());
        }
        waiting.add(new Line(line, null));
        write(now);
    }

    void update(long now) {
        Runnable result;
        while ((result = results.poll()) != null) {
            result.run();
        }
        write(now);
    }

    private void write(long now) {
        if (busy || waiting.isEmpty()) {
            return;
        }
        if (!attempts.ready(now)) {
            dropIntents(attempts.problem());
            return;
        }
        writing = List.copyOf(waiting);
        waiting.clear();
        List<JsonObject> lines = writing.stream().map(Line::json).toList();
        run(() -> {
            String problem = append(lines);
            results.add(() -> written(problem, System.nanoTime()));
        }, () -> written("too much waiting to be written", now));
    }

    private String append(List<JsonObject> lines) {
        try {
            file.append(lines);
            newestFile = file.newest();
            return null;
        } catch (IOException | RuntimeException e) {
            return SnapshotFile.describe(e);
        }
    }

    private void written(String problem, long now) {
        List<Line> lines = writing;
        writing = List.of();
        busy = false;
        if (problem == null) {
            attempts.succeeded();
        } else {
            attempts.failed(problem, now);
            for (int i = lines.size() - 1; i >= 0; i--) {
                if (lines.get(i).done() == null) {
                    waiting.addFirst(lines.get(i));
                }
            }
        }
        lines.stream().filter(line -> line.done() != null).forEach(line -> line.done().accept(problem));
    }

    private void dropIntents(String problem) {
        List<Line> intents = waiting.stream().filter(line -> line.done() != null).toList();
        waiting.removeAll(intents);
        intents.forEach(line -> line.done().accept(problem));
    }

    private void run(Runnable task, Runnable refused) {
        busy = true;
        try {
            disk.execute(task);
        } catch (RejectedExecutionException e) {
            busy = false;
            refused.run();
        }
    }

    /**
     * Reads a page on the disk thread.
     *
     * @param done told on the server thread, with null if it could not be read
     */
    boolean entries(int skip, int most, Consumer<AuditFile.Entries> done) {
        try {
            disk.execute(() -> {
                AuditFile.Entries found = null;
                try {
                    found = file.entries(skip, most);
                } catch (IOException | RuntimeException e) {
                    EventLog.warn("audit_unreadable", "reason", SnapshotFile.describe(e));
                }
                AuditFile.Entries read = found;
                results.add(() -> done.accept(read));
            });
            return true;
        } catch (RejectedExecutionException e) {
            return false;
        }
    }

    /** Reads everything again on the disk thread, to find out whether the log is sound. */
    boolean check(Consumer<AuditFile.Opened> done) {
        try {
            disk.execute(() -> {
                AuditFile.Opened opened = file.open(Instant.now());
                newestFile = opened.newest();
                results.add(() -> done.accept(opened));
            });
            return true;
        } catch (RejectedExecutionException e) {
            return false;
        }
    }

    /** Why nothing can be stored right now, or null. */
    String problem() {
        return attempts.problem();
    }

    /** Lets the next write try at once, after somebody had the log checked. */
    void retry() {
        attempts.succeeded();
    }

    /** Whether a line about this operation is still on its way to the disk. */
    boolean unsaved(long operation) {
        List<Line> all = new ArrayList<>(waiting);
        all.addAll(writing);
        return all.stream().anyMatch(line -> AuditFile.id(line.json()) == operation);
    }

    int newestFile() {
        return newestFile;
    }

    /** Hears the last results and writes what is left. Call only after the disk thread has finished. */
    void finish() {
        Runnable result;
        while ((result = results.poll()) != null) {
            result.run();
        }
        dropIntents("the server stopped");
        if (!waiting.isEmpty()) {
            String problem = append(waiting.stream().map(Line::json).toList());
            if (problem != null) {
                EventLog.warn("storage_failed", "file", "audit", "reason", problem);
            }
            waiting.clear();
        }
    }
}
