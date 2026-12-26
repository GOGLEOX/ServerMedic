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
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;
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
     * @param missed  incidents they haven't been told about in full, newest first
     * @param deleted how many more there were that are no longer kept
     */
    public record Summary(List<Incident> missed, long deleted) {
        public long open() {
            return missed.stream().filter(Incident::open).count();
        }

        public long critical() {
            return missed.stream().filter(i -> i.severity() == Severity.CRITICAL).count();
        }
    }

    private final Supplier<Instant> wallClock;
    private final LongSupplier clock;
    private final Instant startedWall;
    private final long startedAt;

    private final Map<Kind, Detector> detectors = new EnumMap<>(Kind.class);
    private final Map<Kind, AlertGate> gates = new EnumMap<>(Kind.class);
    private final SnapshotFile incidentFile;
    private final SnapshotFile preferenceFile;
    private final Map<UUID, Preference> preferences = new LinkedHashMap<>();
    private final IncidentLog log;
    private boolean historyDamaged;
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
        this.incidentFile = new SnapshotFile(folder.resolve(IncidentFile.NAME), disk);
        this.preferenceFile = new SnapshotFile(folder.resolve(PreferenceFile.NAME), disk);

        loadPreferences(folder.resolve(PreferenceFile.NAME));
        IncidentFile.Loaded loaded = loadIncidents(folder.resolve(IncidentFile.NAME));
        // Numbers stay unique even if the incident file was lost, or old marks would hide new incidents.
        long next = Math.max(loaded.nextId(), preferences.values().stream()
                .mapToLong(p -> Math.max(p.toldThrough(), p.readThrough()) + 1).max().orElse(1));
        this.log = new IncidentLog(loaded.incidents(), next);

        boolean changed = loaded.damagedLines() > 0;
        for (Incident incident : loaded.incidents()) {
            if (incident.open()) {
                log.put(incident.interrupted());
                EventLog.warn("incident_interrupted", "id", incident.id(), "reason", "the server stopped");
                changed = true;
            }
        }
        if (prune(config) || changed) {
            saveIncidents();
        }
        UUID session = UUID.randomUUID();
        for (Kind kind : Kind.values()) {
            detectors.put(kind, new Detector(kind, session, log::takeId));
            gates.put(kind, new AlertGate());
        }
    }

    private IncidentFile.Loaded loadIncidents(Path file) {
        IncidentFile.Loaded nothing = new IncidentFile.Loaded(List.of(), 1, 0, false);
        try {
            byte[] content = LocalFiles.read(file, IncidentFile.MAX_BYTES);
            if (content == null) {
                return nothing;
            }
            IncidentFile.Loaded loaded = IncidentFile.read(content);
            if (loaded.newerSchema()) {
                incidentFile.block("written by a newer version of Server Medic");
            } else if (loaded.damagedLines() > 0) {
                historyDamaged = true;
                LocalFiles.keepDamaged(file);
                EventLog.warn("storage_damaged", "file", IncidentFile.NAME, "lost_lines", loaded.damagedLines(),
                        "kept", loaded.incidents().size(), "detail", "a copy of the damaged file was kept");
            }
            return loaded;
        } catch (IOException e) {
            historyDamaged = true;
            incidentFile.block(SnapshotFile.describe(e));
            return nothing;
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
                    preferenceFile.block("written by a newer version of Server Medic");
                } else {
                    preferences.putAll(loaded);
                }
            } catch (RuntimeException e) {
                LocalFiles.keepDamaged(file);
                EventLog.warn("storage_damaged", "file", PreferenceFile.NAME,
                        "detail", "alert settings start over, a copy of the damaged file was kept");
            }
        } catch (IOException e) {
            preferenceFile.block(SnapshotFile.describe(e));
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
                    log.put(event.incident());
                    gates.get(kind).offer(event);
                    changed = true;
                } else if (detector.open() != null) {
                    log.put(detector.open());
                    changed |= checkpoint;
                }
            }
            if (changed) {
                prune(config);
                saveIncidents();
            }
        }
        incidentFile.update(now);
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
        boolean changed = prune(config);
        if (!config.incidents().enabled()) {
            for (Detector detector : detectors.values()) {
                Incident last = detector.interrupt();
                if (last != null) {
                    log.put(last);
                    changed = true;
                }
            }
        }
        if (changed) {
            saveIncidents();
        }
    }

    /**
     * Uses the time since the start instead of the system clock, so that a clock set forward by mistake
     * doesn't delete the history.
     */
    private boolean prune(MedicConfig config) {
        Instant now = startedWall.plusNanos(clock.getAsLong() - startedAt);
        return log.prune(now, config.incidents().retentionDays(), config.incidents().maximumRecords());
    }

    private void saveIncidents() {
        long now = clock.getAsLong();
        savedAt = now;
        List<Incident> all = log.all();
        long nextId = log.nextId();
        incidentFile.save(() -> IncidentFile.write(all, nextId), now);
    }

    /** Newest first. */
    public List<Incident> all() {
        List<Incident> all = new ArrayList<>(log.all());
        Collections.reverse(all);
        return all;
    }

    public Optional<Incident> find(long id) {
        return log.find(id);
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
        long oldest = log.all().stream().mapToLong(Incident::id).min().orElse(log.nextId());
        preferences.replaceAll((id, each) -> each.withReadThrough(Math.max(each.readThrough(), oldest - 1)));
        Map<UUID, Preference> copy = new LinkedHashMap<>(preferences);
        preferenceFile.save(() -> PreferenceFile.write(copy), clock.getAsLong());
    }

    public void acknowledge(UUID admin, long incident) {
        if (!preference(admin).hasRead(find(incident).orElseThrow())) {
            setPreference(admin, preference(admin).withRead(incident));
        }
    }

    public void acknowledgeAll(UUID admin) {
        setPreference(admin, preference(admin).withReadThrough(log.nextId() - 1));
    }

    /** Remembers that an online admin has seen everything up to now, once nothing is open anymore. */
    public void delivered(UUID admin) {
        long newest = log.nextId() - 1;
        if (open().isEmpty() && preference(admin).toldThrough() < newest) {
            setPreference(admin, preference(admin).withToldThrough(newest));
        }
    }

    /** What to tell an admin who joins. Each incident is only returned once per admin. */
    public Optional<Summary> takeSummary(UUID admin) {
        Preference preference = preference(admin);
        long told = preference.toldThrough();
        List<Incident> missed = all().stream()
                .filter(i -> i.id() > told && preference.covers(i) && !preference.hasRead(i))
                .toList();
        if (missed.isEmpty()) {
            return Optional.empty();
        }
        long kept = all().stream().filter(i -> i.id() > told).count();
        long deleted = told == 0 ? 0 : log.nextId() - 1 - told - kept;
        setPreference(admin, preference.withToldThrough(log.nextId() - 1));
        return Optional.of(new Summary(missed, deleted));
    }

    /** True if part of the history could not be read when the server started. */
    public boolean historyDamaged() {
        return historyDamaged;
    }

    /** Why something isn't being saved right now, or empty if all is well. */
    public Optional<String> storageProblem() {
        String problem = incidentFile.problem() != null ? incidentFile.problem() : preferenceFile.problem();
        return Optional.ofNullable(problem);
    }

    /** Saves the latest state of an open incident, for the next start to pick up. */
    public void beforeStop() {
        if (!open().isEmpty()) {
            saveIncidents();
        }
    }

    /** Writes what is left. Call after the disk thread has finished. */
    public void finish() {
        incidentFile.finish(clock.getAsLong());
        preferenceFile.finish(clock.getAsLong());
    }
}
