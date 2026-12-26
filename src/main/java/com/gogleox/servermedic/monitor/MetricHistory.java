package com.gogleox.servermedic.monitor;

import java.util.Arrays;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalLong;

/**
 * A fixed-size ring of samples held in plain arrays. The slot at {@code open} collects ticks until
 * {@link #commit} closes it. Nothing is allocated while recording.
 */
final class MetricHistory {
    private static final int BYTES_PER_SLOT =
            TickHistogram.BUCKETS * Short.BYTES + 7 * Long.BYTES + 3 * Integer.BYTES + Float.BYTES;
    private static final int UNKNOWN = -1;
    private static final double MAX_TPS = 20;

    private final int slots;
    private final short[] buckets;
    private final long[] endedAt;
    private final long[] covered;
    private final int[] ticks;
    private final long[] tickSum;
    private final long[] tickPeak;
    private final long[] ownSum;
    private final long[] ownPeak;
    private final long[] heap;
    private final float[] cpu;
    private final int[] gcRuns;
    private final int[] gcMillis;
    private int open;
    private int stored;

    MetricHistory(int capacity) {
        slots = capacity + 1;
        buckets = new short[slots * TickHistogram.BUCKETS];
        endedAt = new long[slots];
        covered = new long[slots];
        ticks = new int[slots];
        tickSum = new long[slots];
        tickPeak = new long[slots];
        ownSum = new long[slots];
        ownPeak = new long[slots];
        heap = new long[slots];
        cpu = new float[slots];
        gcRuns = new int[slots];
        gcMillis = new int[slots];
    }

    static long estimateBytes(int capacity) {
        return (capacity + 1L) * BYTES_PER_SLOT;
    }

    int capacity() {
        return slots - 1;
    }

    int stored() {
        return stored;
    }

    int openTicks() {
        return ticks[open];
    }

    void recordTick(long nanos) {
        int bucket = open * TickHistogram.BUCKETS + TickHistogram.bucketOf(nanos);
        if (buckets[bucket] != (short) 0xFFFF) {
            buckets[bucket]++;
        }
        ticks[open]++;
        tickSum[open] += nanos;
        tickPeak[open] = Math.max(tickPeak[open], nanos);
    }

    void recordOwnTime(long nanos) {
        ownSum[open] += nanos;
        ownPeak[open] = Math.max(ownPeak[open], nanos);
    }

    /** Closes the open sample. The collector figures are what happened during it, not totals. */
    void commit(long now, long coveredNanos, JvmReading jvm, OptionalLong runs, OptionalLong millis) {
        endedAt[open] = now;
        covered[open] = coveredNanos;
        heap[open] = jvm == null ? UNKNOWN : jvm.heapUsed();
        cpu[open] = jvm == null || jvm.cpu().isEmpty() ? Float.NaN : (float) jvm.cpu().getAsDouble();
        gcRuns[open] = compact(runs);
        gcMillis[open] = compact(millis);
        open = (open + 1) % slots;
        stored = Math.min(stored + 1, slots - 1);
        clearOpen();
    }

    /** Throws away the open sample, for example after the server was paused. */
    void clearOpen() {
        int from = open * TickHistogram.BUCKETS;
        Arrays.fill(buckets, from, from + TickHistogram.BUCKETS, (short) 0);
        ticks[open] = 0;
        tickSum[open] = 0;
        tickPeak[open] = 0;
        ownSum[open] = 0;
        ownPeak[open] = 0;
    }

    /**
     * Combines the closed samples that ended at least {@code newest} and less than {@code oldest}
     * nanoseconds ago. Empty if there are none.
     */
    Optional<WindowStats> window(long now, long newest, long oldest) {
        long[] counts = new long[TickHistogram.BUCKETS];
        long time = 0;
        long tickCount = 0;
        long sum = 0;
        long peak = 0;
        long own = 0;
        long ownMax = 0;
        long peakHeap = 0;
        double cpuTime = 0;
        long cpuCovered = 0;
        long runs = 0;
        long millis = 0;

        for (int back = 1; back <= stored; back++) {
            int slot = Math.floorMod(open - back, slots);
            long age = now - endedAt[slot];
            if (age >= oldest) {
                break;
            }
            if (age < newest) {
                continue;
            }
            for (int bucket = 0; bucket < TickHistogram.BUCKETS; bucket++) {
                counts[bucket] += Short.toUnsignedInt(buckets[slot * TickHistogram.BUCKETS + bucket]);
            }
            time += covered[slot];
            tickCount += ticks[slot];
            sum += tickSum[slot];
            peak = Math.max(peak, tickPeak[slot]);
            own += ownSum[slot];
            ownMax = Math.max(ownMax, ownPeak[slot]);
            peakHeap = Math.max(peakHeap, heap[slot]);
            if (!Float.isNaN(cpu[slot])) {
                cpuTime += cpu[slot] * (double) covered[slot];
                cpuCovered += covered[slot];
            }
            runs = add(runs, gcRuns[slot]);
            millis = add(millis, gcMillis[slot]);
        }
        if (time <= 0 || tickCount == 0) {
            return Optional.empty();
        }
        long counted = Arrays.stream(counts).sum();
        return Optional.of(new WindowStats(
                time,
                tickCount,
                Math.min(MAX_TPS, tickCount * 1e9 / time),
                sum / tickCount,
                TickHistogram.percentile(counts, counted, peak, 0.95),
                TickHistogram.percentile(counts, counted, peak, 0.99),
                peak,
                own / tickCount,
                ownMax,
                cpuCovered == 0 ? OptionalDouble.empty() : OptionalDouble.of(cpuTime / cpuCovered),
                peakHeap,
                runs == UNKNOWN ? OptionalLong.empty() : OptionalLong.of(runs),
                millis == UNKNOWN ? OptionalLong.empty() : OptionalLong.of(millis)));
    }

    private static int compact(OptionalLong value) {
        return value.isEmpty() ? UNKNOWN : (int) Math.min(Integer.MAX_VALUE, value.getAsLong());
    }

    private static long add(long total, int part) {
        return total == UNKNOWN || part == UNKNOWN ? UNKNOWN : total + part;
    }
}
