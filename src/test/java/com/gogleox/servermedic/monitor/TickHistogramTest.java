package com.gogleox.servermedic.monitor;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TickHistogramTest {

    @Test
    void percentilesStayWithinTheDocumentedErrorOfAnExactSort() {
        Random random = new Random(7);
        long[] ticks = random.doubles(20_000).mapToLong(d -> (long) (100_000 * Math.pow(10, d * 4))).toArray();
        long[] counts = new long[TickHistogram.BUCKETS];
        for (long tick : ticks) {
            counts[TickHistogram.bucketOf(tick)]++;
        }
        Arrays.sort(ticks);
        long peak = ticks[ticks.length - 1];

        for (double fraction : new double[] {0.01, 0.5, 0.95, 0.99, 1}) {
            long exact = ticks[(int) Math.ceil(ticks.length * fraction) - 1];
            long estimate = TickHistogram.percentile(counts, ticks.length, peak, fraction);
            assertTrue(estimate >= exact && estimate <= exact * 1.091,
                    fraction + ": exact " + exact + ", estimate " + estimate);
        }
    }

    @Test
    void extremesFallInTheEndBucketsAndNeverExceedThePeak() {
        assertEquals(0, TickHistogram.bucketOf(0));
        assertEquals(TickHistogram.BUCKETS - 1, TickHistogram.bucketOf(Long.MAX_VALUE));

        long[] counts = new long[TickHistogram.BUCKETS];
        counts[0] = 1;
        assertEquals(10, TickHistogram.percentile(counts, 1, 10, 0.5));
        counts[TickHistogram.BUCKETS - 1] = 1;
        assertEquals(40_000_000_000L, TickHistogram.percentile(counts, 2, 40_000_000_000L, 0.99));
    }
}
