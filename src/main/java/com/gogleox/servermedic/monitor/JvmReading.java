package com.gogleox.servermedic.monitor;

import java.util.OptionalDouble;
import java.util.OptionalLong;

/**
 * One look at the Java process.
 *
 * @param heapMax  empty when the JVM has no fixed limit
 * @param cpu      process load since the previous reading, as a share of all processors, 0 to 1
 * @param gcRuns   total collections since the JVM started
 * @param gcMillis total collection time since the JVM started
 */
public record JvmReading(
        long heapUsed,
        long heapCommitted,
        OptionalLong heapMax,
        long nonHeapUsed,
        OptionalDouble cpu,
        OptionalLong gcRuns,
        OptionalLong gcMillis) {
}
