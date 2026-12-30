package com.gogleox.servermedic.incident;

import com.gogleox.servermedic.config.MedicConfig;
import com.gogleox.servermedic.incident.Incident.Kind;
import com.gogleox.servermedic.log.EventLog;
import com.gogleox.servermedic.monitor.JvmReading;
import com.gogleox.servermedic.monitor.WindowStats;
import com.gogleox.servermedic.storage.LocalFiles;
import com.gogleox.servermedic.storage.SnapshotFile;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Watches the samples for incidents, keeps their history on disk, and knows who wants to hear about
 * them. Used on the server thread only.
 */
public final class Incidents {
    private static final int MAX_ADMINS = 500;
    private static final long CHECKPOINT_NANOS = Duration.ofMinutes(1).toNanos();

    /**
     * What an admin missed.
     *
     * @param count    incidents they haven't been told about in full
     * @param critical how many of those were critical
     * @param open     how many of those are still going on
     * @param newest   the number of the newest one
     * @param deleted  how many more there were that are no longer kept
     */
    public record Summary(int count, long critical, long open, long newest, long deleted) {
    }

    private final Supplier<Instant> wallClock;
    private final LongSupplier clock;
    private final Instant startedWall;
    private final long startedAt;

    private final Map<Kind, Detector> detectors = new EnumMap<>(Kind.class);
    private final Map<Kind, AlertGate> gates = new EnumMap<>(Kind.class);
    private final SnapshotFile preferenceFile;
    private final Map<UUID, Preference> preferences = new LinkedHashMap<>();
    private final History history;
    private long savedAt;

    /**
     * Reads what earlier runs left behind. Problems are logged and never stop the server.
     *
     * @param folder    the mod's folder inside the world
     * @param disk      runs the writes
     * @param wallClock for timestamps only
     * @param clock     for everything measured, like {@link System#nanoTime()}
     */
    public Incidents(Path folder, Executor disk, Supplier<Instant> wallClock, LongSupplier clock,
                     MedicConfig config) {
        this.wallClock = wallClock;
        this.clock = clock;
        this.startedWall = wallClock.get();
        this.startedAt = clock.getAsLong();
        this.savedAt = startedAt;
        this.preferenceFile = new SnapshotFile(folder.resolve(PreferenceFile.NAME), disk);

        loadPreferences(folder.resolve(PreferenceFile.NAME));
        this.history = new History(folder.resolve(IncidentFile.NAME), disk);
        // Numbers stay unique even if the incident file was lost, or old marks would hide new incidents.
        preferences.values().forEach(p -> history.skipTo(Math.max(p.toldThrough(), p.readThrough()) + 1));
        prune(config);
        history.tidy();
        history.save(startedAt);
        UUID session = UUID.randomUUID();
        for (Kind kind : Kind.values()) {
            detectors.put(kind, new Detector(kind, session, history::takeId));
            gates.put(kind, new AlertGate());
        }
    }

    private void loadPreferences(Path file) {
        try {
            byte[] content = LocalFiles.read(file, PreferenceFile.MAX_BYTES);
            if (content == null) {
                return;
            }
            try {
                Map<UUID, Preference> loaded = PreferenceFile.read(content);
                if (loaded == null) {
                    preferenceFile.attempts().block("written by a newer version of Server Medic");
                } else {
                    preferences.putAll(loaded);
                }
            } catch (RuntimeException e) {
                LocalFiles.keepDamaged(file);
                EventLog.warn("storage_damaged", "file", PreferenceFile.NAME,
                        "detail", "alert settings start over, a copy of the damaged file was kept");
            }
        } catch (IOException e) {
            preferenceFile.attempts().block(SnapshotFile.describe(e));
        }
    }

    /**
     * Looks at the sample that just closed.
     *
     * @param jvm null if memory could not be read
     */
    public void sample(long now, WindowStats stats, JvmReading jvm, MedicConfig config) {
        if (config.incidents().enabled()) {
            Sample sample = Sample.of(now, stats, jvm);
            boolean checkpoint = now - savedAt >= CHECKPOINT_NANOS;
            boolean changed = false;
            for (Kind kind : Kind.values()) {
                Detector detector = detectors.get(kind);
                Event event = detector.sample(sample, wallClock.get(), config.alerts());
                if (event != null) {
                    history.put(event.incident());
                    gates.get(kind).offer(event);
                    changed = true;
                } else if (detector.open() != null) {
                    if (checkpoint) {
                        history.put(detector.open());
                        changed = true;
                    }
                }
            }
            if (changed) {
                prune(config);
                savedAt = now;
            }
        }
        history.save(now);
        preferenceFile.update(now);
    }

    /** Alerts that are due, each returned once. Also writes them to the server log. */
    public List<Event> takeAlerts(long now, MedicConfig config) {
        long cooldown = Duration.ofSeconds(config.alerts().cooldownSeconds()).toNanos();
        List<Event> due = new ArrayList<>();
        for (AlertGate gate : gates.values()) {
            Event event = gate.take(now, cooldown);
            if (event != null) {
                due.add(event);
                logAlert(event);
            }
        }
        return due;
    }

    private static void logAlert(Event event) {
        Incident i = event.incident();
        Object[] fields = {"id", i.id(), "kind", i.kind(), "severity", i.severity(),
                "lasted", i.observed().toSeconds() + "s", "worst_tps", String.format(Locale.ROOT,
                "%.1f", i.worst().tps()), "worst_tick_ms", Math.round(i.worst().tick())};
        if (event.type() == Event.Type.RECOVERED) {
            EventLog.info("incident_recovered", fields);
        } else {
            EventLog.warn(event.type() == Event.Type.OPENED ? "incident_opened" : "incident_escalated", fields);
        }
    }

    /** Takes over new settings. Turning incidents off leaves an open one marked as interrupted. */
    public void configure(MedicConfig config) {
        prune(config);
        if (!config.incidents().enabled()) {
            for (Detector detector : detectors.values()) {
                Incident last = detector.interrupt();
                if (last != null) {
                    history.put(last);
                }
            }
        }
        history.save(clock.getAsLong());
    }

    /**
     * Uses the time since the start instead of the system clock, so that a clock set forward by mistake
     * doesn't delete the history.
     */
    private void prune(MedicConfig config) {
        Instant now = startedWall.plusNanos(clock.getAsLong() - startedAt);
        history.prune(now, config.incidents().retentionDays(), config.incidents().maximumRecords());
    }

    /** The numbers of all kept incidents, newest first. */
    public List<Long> ids() {
        return List.copyOf(history.entries().descendingKeySet());
    }

    public boolean has(long id) {
        return history.entries().containsKey(id);
    }

    /**
     * Gets incidents in the order asked for. The newest are handed over right away, older ones once they
     * are read from disk.
     *
     * @param done called on the server thread with what was found, or null if the file can't be read
     */
    public void load(Collection<Long> ids, Executor serverThread, Consumer<List<Incident>> done) {
        history.load(ids, serverThread, loaded -> done.accept(loaded == null ? null : current(loaded)));
    }

    /** The newest few, newest first. */
    public List<Incident> recent() {
        return current(history.recent());
    }

    /** What is saved about an open incident can be a little behind. */
    private List<Incident> current(List<Incident> saved) {
        return saved.stream()
                .map(incident -> open().stream().filter(i -> i.id() == incident.id()).findFirst().orElse(incident))
                .toList();
    }

    public List<Incident> open() {
        return detectors.values().stream().map(Detector::open).filter(i -> i != null).toList();
    }

    public Preference preference(UUID admin) {
        return preferences.getOrDefault(admin, Preference.DEFAULT);
    }

    public void setPreference(UUID admin, Preference preference) {
        // Put back at the end, so that the longest unchanged one is first in line to go.
        preferences.remove(admin);
        preferences.put(admin, preference);
        if (preferences.size() > MAX_ADMINS) {
            preferences.remove(preferences.keySet().iterator().next());
        }
        long oldest = history.entries().isEmpty() ? history.newestId() + 1 : history.entries().firstKey();
        preferences.replaceAll((id, each) -> each.withReadThrough(Math.max(each.readThrough(), oldest - 1)));
        Map<UUID, Preference> copy = new LinkedHashMap<>(preferences);
        preferenceFile.save(() -> PreferenceFile.write(copy), clock.getAsLong());
    }

    public void acknowledge(UUID admin, long incident) {
        if (!preference(admin).hasRead(incident)) {
            setPreference(admin, preference(admin).withRead(incident));
        }
    }

    public void acknowledgeAll(UUID admin) {
        setPreference(admin, preference(admin).withReadThrough(history.newestId()));
    }

    /** Remembers that an online admin has seen everything up to now, once nothing is open anymore. */
    public void delivered(UUID admin) {
        long newest = history.newestId();
        if (open().isEmpty() && preference(admin).toldThrough() < newest) {
            setPreference(admin, preference(admin).withToldThrough(newest));
        }
    }

    /** What to tell an admin who joins. Each incident is only returned once per admin. */
    public Optional<Summary> takeSummary(UUID admin) {
        Preference preference = preference(admin);
        long told = preference.toldThrough();
        var untold = history.entries().tailMap(told, false).values();
        List<History.Entry> missed = untold.stream()
                .filter(entry -> preference.covers(entry.severity()) && !preference.hasRead(entry.id()))
                .toList();
        if (missed.isEmpty()) {
            return Optional.empty();
        }
        Summary summary = new Summary(missed.size(),
                missed.stream().filter(entry -> entry.severity() == Severity.CRITICAL).count(),
                missed.stream().filter(History.Entry::open).count(),
                missed.get(missed.size() - 1).id(),
                told == 0 ? 0 : history.newestId() - told - untold.size());
        setPreference(admin, preference.withToldThrough(history.newestId()));
        return Optional.of(summary);
    }

    /** True if part of the history could not be read when the server started. */
    public boolean historyDamaged() {
        return history.damaged();
    }

    /** Why something isn't being saved right now, or empty if all is well. */
    public Optional<String> storageProblem() {
        return Optional.ofNullable(history.attempts().problem())
                .or(() -> Optional.ofNullable(preferenceFile.attempts().problem()));
    }

    /** Saves the latest state of an open incident, for the next start to pick up. */
    public void beforeStop() {
        open().forEach(history::put);
        history.save(clock.getAsLong());
    }

    /** Writes what is left. Call after the disk thread has finished. */
    public void finish() {
        history.finish(clock.getAsLong());
        preferenceFile.finish(clock.getAsLong());
    }
}
