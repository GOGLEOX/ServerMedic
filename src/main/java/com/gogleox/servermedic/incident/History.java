package com.gogleox.servermedic.incident;

import com.gogleox.servermedic.log.EventLog;
import com.gogleox.servermedic.storage.Attempts;
import com.gogleox.servermedic.storage.LocalFiles;
import com.gogleox.servermedic.storage.SnapshotFile;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/**
 * The incidents still kept. A short entry for each stays in memory, the rest is read from the file when
 * somebody asks. Used on the server thread, which never waits for the disk after the start.
 */
final class History {
    /** The newest ones are kept whole, so that the first page is there at once. */
    private static final int RECENT = 10;
    /** The most that is held back for a disk that doesn't work. */
    private static final int MAX_UNSAVED = 50;
    /** Outdated lines the file may hold beyond one per incident before it is rewritten. */
    private static final int SPARE_LINES = 100;

    /** What is needed about every incident without reading it. */
    record Entry(long id, Severity severity, boolean open, Instant lastBadAt) {
        static Entry of(Incident incident) {
            return new Entry(incident.id(), incident.severity(), incident.open(), incident.lastBadAt());
        }
    }

    private final IncidentFile file;
    private final Executor disk;
    private final Attempts attempts = new Attempts(IncidentFile.NAME);
    private final TreeMap<Long, Entry> entries = new TreeMap<>();
    private final TreeMap<Long, Incident> recent = new TreeMap<>();
    private final TreeMap<Long, Incident> unsaved = new TreeMap<>();
    private long nextId;
    private int lines;
    private boolean compact;
    private boolean damaged;

    private List<Incident> writing;
    /** Set by the disk thread when a write ends. Empty text means it worked. */
    private volatile String outcome;

    /** Reads the file once. Incidents that were open are marked as interrupted. */
    History(Path path, Executor disk) {
        this.disk = disk;
        this.file = new IncidentFile(path);
        List<Incident> cutShort = new ArrayList<>();
        try {
            IncidentFile.Loaded loaded = file.load(incident -> {
                entries.put(incident.id(), Entry.of(incident));
                keepRecent(incident);
                cutShort.removeIf(i -> i.id() == incident.id());
                if (incident.open()) {
                    cutShort.add(incident.interrupted());
                }
            });
            nextId = loaded.nextId();
            lines = loaded.lines();
            if (loaded.newerSchema()) {
                attempts.block("written by a newer version of Server Medic");
            } else if (loaded.damagedLines() > 0) {
                damaged = true;
                compact = true;
                LocalFiles.keepDamaged(path);
                EventLog.warn("storage_damaged", "file", IncidentFile.NAME, "lost_lines", loaded.damagedLines(),
                        "kept", entries.size(), "detail", "a copy of the damaged file was kept");
            }
        } catch (IOException e) {
            damaged = true;
            nextId = Math.max(1, nextId);
            attempts.block(SnapshotFile.describe(e));
        }
        for (Incident incident : cutShort) {
            put(incident);
            EventLog.warn("incident_interrupted", "id", incident.id(), "reason", "the server stopped");
        }
    }

    Attempts attempts() {
        return attempts;
    }

    /** True if part of the history could not be read when the server started. */
    boolean damaged() {
        return damaged;
    }

    long takeId() {
        return nextId++;
    }

    long newestId() {
        return nextId - 1;
    }

    void skipTo(long id) {
        nextId = Math.max(nextId, id);
    }

    NavigableMap<Long, Entry> entries() {
        return entries;
    }

    /** Takes over the latest state of an incident without saving it yet. */
    void put(Incident incident) {
        entries.put(incident.id(), Entry.of(incident));
        keepRecent(incident);
        unsaved.put(incident.id(), incident);
        if (unsaved.size() > MAX_UNSAVED) {
            long lost = unsaved.pollFirstEntry().getKey();
            entries.remove(lost);
        }
    }

    private void keepRecent(Incident incident) {
        recent.put(incident.id(), incident);
        if (recent.size() > RECENT) {
            recent.pollFirstEntry();
        }
    }

    /** Drops what is too old or too much. An open incident always stays. */
    void prune(Instant now, int days, int maximum) {
        Instant oldest = now.minus(Duration.ofDays(days));
        int excess = entries.size() - maximum;
        for (Entry entry : List.copyOf(entries.values())) {
            if (!entry.open() && (excess > 0 || entry.lastBadAt().isBefore(oldest))) {
                entries.remove(entry.id());
                recent.remove(entry.id());
                unsaved.remove(entry.id());
                excess--;
            }
        }
    }

    /** Once at the start, so that nothing outdated stays in the file for long. */
    void tidy() {
        compact |= lines > entries.size();
    }

    /** Takes in the result of the last write and starts the next one if something is due. */
    void save(long now) {
        finishWrite(now);
        if (writing != null || !attempts.ready(now) || unsaved.isEmpty() && !compact) {
            return;
        }
        writing = List.copyOf(unsaved.values());
        Runnable write = writeTask();
        try {
            disk.execute(write);
        } catch (RejectedExecutionException e) {
            outcome = "too much waiting to be written";
        }
    }

    private Runnable writeTask() {
        List<Incident> batch = writing;
        long next = nextId;
        boolean rewrite = compact || lines + batch.size() > 2 * entries.size() + SPARE_LINES;
        Set<Long> keep = rewrite ? new TreeSet<>(entries.keySet()) : null;
        compact = rewrite;
        return () -> {
            try {
                if (!batch.isEmpty()) {
                    file.append(batch, next);
                }
                if (keep != null) {
                    file.compact(keep, next);
                }
                outcome = "";
            } catch (IOException | RuntimeException e) {
                outcome = SnapshotFile.describe(e);
            }
        };
    }

    private void finishWrite(long now) {
        String result = outcome;
        if (writing == null || result == null) {
            return;
        }
        outcome = null;
        if (result.isEmpty()) {
            // An incident that changed in the meantime is a different object and stays.
            writing.forEach(incident -> unsaved.remove(incident.id(), incident));
            lines = compact ? entries.size() : lines + writing.size();
            compact = false;
            attempts.succeeded();
        } else {
            attempts.failed(result, now);
        }
        writing = null;
    }

    /** Writes whatever is left. Call only after the disk thread has finished. */
    void finish(long now) {
        finishWrite(now);
        if (!attempts.blocked() && (!unsaved.isEmpty() || compact)) {
            writing = List.copyOf(unsaved.values());
            writeTask().run();
            finishWrite(now);
        }
    }

    /** The ones kept in memory, newest first. */
    List<Incident> recent() {
        return List.copyOf(recent.descendingMap().values());
    }

    /**
     * Gets incidents in the order asked for. Those in memory are handed over right away, others after
     * the disk thread has read them.
     *
     * @param done called on the server thread with what was found, or null if the file can't be read
     */
    void load(Collection<Long> ids, Executor serverThread, Consumer<List<Incident>> done) {
        Map<Long, Incident> found = new TreeMap<>();
        List<Long> missing = new ArrayList<>();
        for (long id : ids) {
            Incident incident = unsaved.getOrDefault(id, recent.get(id));
            if (incident != null) {
                found.put(id, incident);
            } else if (entries.containsKey(id)) {
                missing.add(id);
            }
        }
        if (missing.isEmpty()) {
            done.accept(inOrder(ids, found));
            return;
        }
        try {
            disk.execute(() -> {
                List<Incident> read = null;
                try {
                    read = file.read(missing);
                } catch (IOException | RuntimeException e) {
                    EventLog.warn("storage_unreadable", "file", IncidentFile.NAME,
                            "reason", SnapshotFile.describe(e));
                }
                List<Incident> result = read;
                serverThread.execute(() -> {
                    if (result != null) {
                        result.forEach(incident -> found.put(incident.id(), incident));
                    }
                    done.accept(result == null ? null : inOrder(ids, found));
                });
            });
        } catch (RejectedExecutionException e) {
            done.accept(null);
        }
    }

    private static List<Incident> inOrder(Collection<Long> ids, Map<Long, Incident> found) {
        return ids.stream().map(found::get).filter(incident -> incident != null).toList();
    }
}
