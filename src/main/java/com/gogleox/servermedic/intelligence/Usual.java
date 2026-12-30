package com.gogleox.servermedic.intelligence;

import java.util.Arrays;
import java.util.Optional;

/**
 * What a value normally looks like. The median and the median distance from it hardly move when a few
 * samples are far off.
 */
record Usual(double median, double spread) {
    static final int MIN_SAMPLES = 12;
    /** Turns the median distance into something comparable to a standard deviation. */
    private static final double SPREAD_SCALE = 1.4826;
    private static final double MAX_SPREADS = 3;

    /** Empty if there are too few samples to call anything usual. */
    static Optional<Usual> of(double[] values) {
        if (values.length < MIN_SAMPLES) {
            return Optional.empty();
        }
        double median = median(values);
        double[] distances = Arrays.stream(values).map(value -> Math.abs(value - median)).toArray();
        return Optional.of(new Usual(median, median(distances) * SPREAD_SCALE));
    }

    /**
     * Whether a value is clearly higher than usual. It has to be higher by an amount that matters, by a
     * share that matters, and by more than the value normally moves around.
     */
    boolean exceededBy(double value, double minDifference, double minRatio) {
        double difference = value - median;
        return difference >= minDifference && value >= median * minRatio && difference > spread * MAX_SPREADS;
    }

    private static double median(double[] values) {
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        int middle = sorted.length / 2;
        return sorted.length % 2 == 1 ? sorted[middle] : (sorted[middle - 1] + sorted[middle]) / 2;
    }
}
