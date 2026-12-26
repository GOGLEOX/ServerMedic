package com.gogleox.servermedic.incident;

import com.gogleox.servermedic.monitor.JvmReading;
import com.gogleox.servermedic.monitor.WindowStats;

import java.util.OptionalInt;

/**
 * One closed monitoring sample, as the detectors see it.
 *
 * @param endedAt {@link System#nanoTime()} when it closed
 */
record Sample(long endedAt, long coveredNanos, Incident.Levels levels, double peakTick) {

    /** @param jvm null if memory could not be read */
    static Sample of(long endedAt, WindowStats stats, JvmReading jvm) {
        OptionalInt heap = jvm == null || jvm.heapMax().isEmpty()
                ? OptionalInt.empty()
                : OptionalInt.of((int) (jvm.heapUsed() * 100 / jvm.heapMax().getAsLong()));
        return new Sample(endedAt, stats.coveredNanos(),
                new Incident.Levels(stats.tps(), stats.meanNanos() / 1e6, heap), stats.peakNanos() / 1e6);
    }

    long startedAt() {
        return endedAt - coveredNanos;
    }
}
