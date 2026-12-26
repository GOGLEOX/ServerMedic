package com.gogleox.servermedic.incident;

import com.gogleox.servermedic.config.MedicConfig.Alerts;
import com.gogleox.servermedic.incident.Incident.Kind;
import com.gogleox.servermedic.incident.Incident.Levels;
import com.gogleox.servermedic.incident.Incident.State;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Turns samples into incidents of one kind. An incident opens after an unbroken bad stretch and ends
 * after an unbroken healthy one. Values between the two limits count as neither.
 */
final class Detector {
    /** How far past the warning limit a value must be before it counts as healthy again. */
    private static final double TPS_MARGIN = 0.5;
    private static final double TICK_SHARE = 0.9;
    private static final int HEAP_MARGIN = 5;
    /** The TPS margin stops here, so that a warning limit near 20 can still be recovered from. */
    private static final double RECOVERABLE_TPS = 19.5;

    private final Kind kind;
    private final UUID session;
    private final LongSupplier ids;

    private Incident open;
    private Levels lastHealthy;
    private long lastEnd;
    private boolean anySample;

    private long badNanos;
    private long criticalNanos;
    private long healthyNanos;

    private Instant startedAt;
    private Instant lastBadAt;
    private long observedNanos;
    private long observedToLastBad;
    private Levels before;
    private Levels worst;
    private double peakTick;

    /** @param ids gives the next incident its number */
    Detector(Kind kind, UUID session, LongSupplier ids) {
        this.kind = kind;
        this.session = session;
        this.ids = ids;
    }

    /** The current incident, or null. */
    Incident open() {
        return open;
    }

    /**
     * @param wall the system clock, used for timestamps only
     * @return what changed, or null
     */
    Event sample(Sample sample, Instant wall, Alerts limits) {
        Severity severity = severity(sample.levels(), limits);
        if (severity == Severity.NONE) {
            return null;
        }
        if (!anySample || sample.startedAt() != lastEnd) {
            // Nothing is known about the time in between, so no stretch continues across it.
            badNanos = 0;
            criticalNanos = 0;
            healthyNanos = 0;
        }
        anySample = true;
        lastEnd = sample.endedAt();

        boolean bad = severity != Severity.GOOD;
        boolean healthy = !bad && healthy(sample.levels(), limits);
        long covered = sample.coveredNanos();
        if (open == null && bad && badNanos == 0) {
            begin(sample, wall);
        }
        badNanos = bad ? badNanos + covered : 0;
        criticalNanos = severity == Severity.CRITICAL ? criticalNanos + covered : 0;
        healthyNanos = healthy ? healthyNanos + covered : 0;
        if (healthy && open == null) {
            lastHealthy = sample.levels();
        }
        if (open == null && !bad) {
            return null;
        }

        observedNanos += covered;
        if (!healthy) {
            worst = worst.worse(sample.levels());
            peakTick = Math.max(peakTick, sample.peakTick());
            lastBadAt = wall;
            observedToLastBad = observedNanos;
        }
        long sustained = Duration.ofSeconds(limits.sustainedDurationSeconds()).toNanos();
        Severity reached = criticalNanos >= sustained ? Severity.CRITICAL : Severity.WARNING;
        if (open == null) {
            if (badNanos < sustained) {
                return null;
            }
            open = snapshot(ids.getAsLong(), reached, State.OPEN, null);
            return new Event(Event.Type.OPENED, open);
        }
        if (healthyNanos >= Duration.ofSeconds(limits.recoveryDurationSeconds()).toNanos()) {
            Incident closed = snapshot(open.id(), open.severity(), State.RECOVERED, sample.levels());
            open = null;
            badNanos = 0;
            lastHealthy = sample.levels();
            return new Event(Event.Type.RECOVERED, closed);
        }
        boolean escalated = reached.compareTo(open.severity()) > 0;
        open = snapshot(open.id(), reached.or(open.severity()), State.OPEN, null);
        return escalated ? new Event(Event.Type.ESCALATED, open) : null;
    }

    /** Gives up on the current incident without claiming it ended. Returns it, or null. */
    Incident interrupt() {
        Incident last = open == null ? null : open.interrupted();
        open = null;
        badNanos = 0;
        return last;
    }

    private void begin(Sample sample, Instant wall) {
        startedAt = wall.minusNanos(sample.coveredNanos());
        observedNanos = 0;
        before = lastHealthy;
        worst = sample.levels();
        peakTick = 0;
    }

    private Incident snapshot(long id, Severity severity, State state, Levels after) {
        return new Incident(id, session, kind, severity, state, startedAt, lastBadAt,
                Duration.ofNanos(observedToLastBad), before, worst, peakTick, after);
    }

    private Severity severity(Levels levels, Alerts limits) {
        if (kind == Kind.LAG) {
            return Severity.ofTps(levels.tps(), limits).or(Severity.ofTickTime((long) (levels.tick() * 1e6), limits));
        }
        if (levels.heapPercent().isEmpty()) {
            return Severity.NONE;
        }
        // A full heap is normal for Java up to a point, so on its own it never counts as critical.
        return levels.heapPercent().getAsInt() >= limits.warningHeapPercent() ? Severity.WARNING : Severity.GOOD;
    }

    private boolean healthy(Levels levels, Alerts limits) {
        if (kind == Kind.LAG) {
            double tps = Math.max(limits.warningTps(), Math.min(RECOVERABLE_TPS, limits.warningTps() + TPS_MARGIN));
            return levels.tps() >= tps && levels.tick() <= limits.warningMspt() * TICK_SHARE;
        }
        return levels.heapPercent().getAsInt() < limits.warningHeapPercent() - HEAP_MARGIN;
    }
}
