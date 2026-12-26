package com.gogleox.servermedic.monitor;

import java.util.OptionalDouble;
import java.util.OptionalLong;

/**
 * Measurements over a recent stretch of time.
 *
 * @param coveredNanos how much time the numbers really cover, which is less than asked for after a start
 * @param tps          ticks finished per second of real time, at most 20
 * @param ownMeanNanos Server Medic's own time per tick
 * @param cpu          average process load as a share of all processors, 0 to 1
 * @param peakHeap     highest heap use seen when sampling, in bytes
 * @param gcRuns       garbage collections, empty if the JVM doesn't report them
 */
public record WindowStats(
        long coveredNanos,
        long ticks,
        double tps,
        long meanNanos,
        long p95Nanos,
        long p99Nanos,
        long peakNanos,
        long ownMeanNanos,
        long ownPeakNanos,
        OptionalDouble cpu,
        long peakHeap,
        OptionalLong gcRuns,
        OptionalLong gcMillis) {
}
