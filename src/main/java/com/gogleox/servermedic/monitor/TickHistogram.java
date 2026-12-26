package com.gogleox.servermedic.monitor;

/**
 * Maps tick durations to buckets that each cover about 9%, so percentiles over many minutes can be
 * worked out without keeping every tick. A percentile read from it is never too low and at most 9.1%
 * too high.
 */
final class TickHistogram {
    static final int BUCKETS = 128;
    private static final int PER_DOUBLING = 8;
    /** Everything up to 1/16 ms shares the first bucket. Anything past about 3.8 s shares the last. */
    private static final double FIRST_BOUND_NANOS = 62_500;

    private TickHistogram() {
    }

    static int bucketOf(long nanos) {
        if (nanos <= FIRST_BOUND_NANOS) {
            return 0;
        }
        double doublings = Math.log(nanos / FIRST_BOUND_NANOS) / Math.log(2);
        return (int) Math.min(BUCKETS - 1, Math.ceil(doublings * PER_DOUBLING));
    }

    /**
     * Nearest-rank percentile.
     *
     * @param counts ticks per bucket
     * @param peak   longest tick in the same data, which no percentile can exceed
     */
    static long percentile(long[] counts, long total, long peak, double fraction) {
        long rank = Math.max(1, (long) Math.ceil(total * fraction));
        long seen = 0;
        for (int bucket = 0; bucket < BUCKETS - 1; bucket++) {
            seen += counts[bucket];
            if (seen >= rank) {
                double bound = FIRST_BOUND_NANOS * Math.pow(2, (double) bucket / PER_DOUBLING);
                return Math.min(peak, (long) Math.ceil(bound));
            }
        }
        return peak;
    }
}
