package com.gogleox.servermedic.monitor;

import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;

/**
 * One closed sample from the history. Whatever wasn't measured at that time is empty.
 *
 * @param endedAt  {@link System#nanoTime()} when it closed
 * @param tickMs   average tick time
 * @param peakMs   slowest tick
 * @param heap     bytes in use when it closed
 * @param cpu      process load as a share of all processors, 0 to 1
 * @param gcMillis time spent on garbage collection during the sample
 */
public record Reading(
        long endedAt,
        long coveredNanos,
        double tps,
        double tickMs,
        double peakMs,
        OptionalLong heap,
        OptionalDouble cpu,
        OptionalLong gcMillis,
        OptionalInt chunks,
        OptionalInt entities,
        OptionalInt players) {
}
