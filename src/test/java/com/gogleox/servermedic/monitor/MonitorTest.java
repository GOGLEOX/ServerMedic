package com.gogleox.servermedic.monitor;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MonitorTest {
    private static final long MS = 1_000_000;
    private static final Duration MINUTE = Duration.ofMinutes(1);

    private final List<RuntimeException> failures = new ArrayList<>();
    private JvmReading jvm = jvm(OptionalDouble.of(0.25), OptionalLong.of(0));
    private WorldReading world = new WorldReading(0, List.of(
            new WorldReading.Dimension("a:a", 10, OptionalInt.of(5), 0)));
    /** Starts below zero because nanoTime is allowed to. */
    private long now = -3_000 * MS;

    private Monitor monitor(int intervalSeconds, int minutes) {
        return monitor(intervalSeconds, minutes, () -> jvm, () -> world);
    }

    private Monitor monitor(int intervalSeconds, int minutes, Supplier<JvmReading> jvm, Supplier<WorldReading> world) {
        return new Monitor(Duration.ofSeconds(intervalSeconds), Duration.ofMinutes(minutes), jvm, world, failures::add);
    }

    /** Runs ticks that each take {@code work} ms and start {@code spacing} ms apart. */
    private void run(Monitor monitor, int ticks, long work, long spacing) {
        for (int i = 0; i < ticks; i++) {
            monitor.tickStarted(now);
            monitor.tickEnded(now + work * MS, true);
            now += spacing * MS;
        }
    }

    @Test
    void nothingIsReportedUntilASampleIsComplete() {
        Monitor monitor = monitor(5, 60);
        assertTrue(monitor.window(now, MINUTE).isEmpty());

        run(monitor, 50, 10, 50);
        assertTrue(monitor.window(now, MINUTE).isEmpty());
        assertTrue(monitor.jvm().isEmpty());

        run(monitor, 60, 10, 50);
        assertEquals(5, monitor.window(now, MINUTE).orElseThrow().coveredNanos() / 1e9, 0.1);
    }

    @Test
    void healthyServerRunsAtTwentyWhateverTheTickTimeIs() {
        Monitor monitor = monitor(5, 60);
        run(monitor, 1300, 10, 50);

        WindowStats stats = monitor.window(now, MINUTE).orElseThrow();
        assertEquals(20, stats.tps(), 0.05);
        assertEquals(10 * MS, stats.meanNanos());
        assertEquals(10 * MS, stats.peakNanos());
    }

    /** Ticks can be cheap while something between them holds the server up. */
    @Test
    void tpsFollowsRealTimeAndNotTickTime() {
        Monitor monitor = monitor(5, 60);
        run(monitor, 700, 10, 100);

        WindowStats stats = monitor.window(now, MINUTE).orElseThrow();
        assertEquals(10, stats.tps(), 0.05);
        assertEquals(10 * MS, stats.meanNanos());
    }

    @Test
    void catchingUpNeverShowsMoreThanTwenty() {
        Monitor monitor = monitor(5, 60);
        run(monitor, 2000, 5, 10);

        assertEquals(20, monitor.window(now, MINUTE).orElseThrow().tps());
    }

    @Test
    void shortWindowsForgetASpikeThatLongerOnesKeep() {
        Monitor monitor = monitor(5, 60);
        run(monitor, 100, 10, 50);
        run(monitor, 1, 900, 900);
        run(monitor, 1300, 10, 50);

        assertEquals(10 * MS, monitor.window(now, MINUTE).orElseThrow().peakNanos());
        assertEquals(900 * MS, monitor.window(now, Duration.ofMinutes(5)).orElseThrow().peakNanos());
    }

    @Test
    void readingsKeepWhatWasKnownAtTheTime() {
        Monitor monitor = monitor(5, 5);
        world = null;
        run(monitor, 101, 10, 50);
        world = new WorldReading(3, List.of(new WorldReading.Dimension("a:a", 10, OptionalInt.of(5), 0)));
        run(monitor, 202, 20, 50);

        List<Reading> readings = monitor.readings(100);
        assertEquals(3, readings.size());
        assertEquals(OptionalInt.empty(), readings.get(0).entities());
        assertEquals(OptionalInt.empty(), readings.get(0).players());
        assertEquals(OptionalInt.of(5), readings.get(2).entities());
        assertEquals(OptionalInt.of(3), readings.get(2).players());
        assertEquals(20, readings.get(2).tickMs(), 0.01);
        assertTrue(readings.get(0).endedAt() < readings.get(2).endedAt());
        assertEquals(readings.subList(1, 3), monitor.readings(2));
    }

    @Test
    void historyIsFixedInSizeAndDropsTheOldest() {
        Monitor monitor = monitor(5, 5);
        assertEquals(60, monitor.samplesKept());
        long bytes = monitor.trackedBytes();

        run(monitor, 1, 900, 900);
        run(monitor, 20 * 60 * 12, 10, 50);

        assertEquals(60, monitor.samplesStored());
        assertEquals(bytes, monitor.trackedBytes());
        WindowStats all = monitor.window(now, Duration.ofHours(1)).orElseThrow();
        assertEquals(300, all.coveredNanos() / 1e9, 2);
        assertEquals(10 * MS, all.peakNanos());
    }

    @Test
    void defaultHistoryStaysFarBelowTheMemoryTarget() {
        assertTrue(Monitor.estimateBytes(Duration.ofSeconds(5), Duration.ofMinutes(60)) < 1024 * 1024);
    }

    @Test
    void aLongPauseIsNotCountedAsLag() {
        Monitor monitor = monitor(5, 60);
        run(monitor, 650, 10, 50);
        now += Duration.ofMinutes(4).toNanos();
        run(monitor, 650, 10, 50);

        assertEquals(20, monitor.window(now, Duration.ofMinutes(15)).orElseThrow().tps(), 0.05);
    }

    @Test
    void aHangInsideATickIsCounted() {
        Monitor monitor = monitor(5, 60);
        run(monitor, 1, 90_000, 90_000);

        WindowStats stats = monitor.window(now, Duration.ofMinutes(5)).orElseThrow();
        assertEquals(90_000 * MS, stats.peakNanos());
        assertTrue(stats.tps() < 0.1);
    }

    @Test
    void oddClocksAndEventsAreIgnored() {
        Monitor monitor = monitor(5, 60);
        monitor.tickEnded(now, true);
        monitor.tickStarted(now);
        monitor.tickEnded(now - MS, true);
        monitor.tickEnded(now + MS, true);
        assertEquals(0, monitor.samplesStored());

        now -= 1000 * MS;
        run(monitor, 200, 10, 50);
        assertEquals(20, monitor.window(now, MINUTE).orElseThrow().tps(), 0.5);
    }

    @Test
    void missingCpuAndCollectorFiguresStayUnknown() {
        jvm = jvm(OptionalDouble.empty(), OptionalLong.empty());
        Monitor monitor = monitor(5, 60);
        run(monitor, 300, 10, 50);

        WindowStats stats = monitor.window(now, MINUTE).orElseThrow();
        assertTrue(stats.cpu().isEmpty());
        assertTrue(stats.gcRuns().isEmpty());
    }

    @Test
    void collectionsAreCountedFromTheStart() {
        long[] runs = {40};
        Monitor monitor = monitor(5, 5, () -> jvm(OptionalDouble.of(0.5), OptionalLong.of(runs[0] += 2)), null);
        run(monitor, 110, 10, 50);
        assertEquals(2, monitor.window(now, MINUTE).orElseThrow().gcRuns().orElseThrow());

        run(monitor, 200, 10, 50);
        assertEquals(6, monitor.window(now, MINUTE).orElseThrow().gcRuns().orElseThrow());
        assertEquals(0.5, monitor.window(now, MINUTE).orElseThrow().cpu().orElseThrow());
    }

    @Test
    void aFailingReadingIsReportedAndTimingCarriesOn() {
        Monitor monitor = monitor(5, 60, () -> {
            throw new IllegalStateException("jvm");
        }, () -> {
            throw new IllegalStateException("world");
        });
        run(monitor, 150, 10, 50);

        assertEquals(3, failures.size());
        assertTrue(monitor.jvm().isEmpty());
        assertTrue(monitor.world().isEmpty());
        assertEquals(20, monitor.window(now, MINUTE).orElseThrow().tps(), 0.5);
    }

    @Test
    void worldCountsAreSkippedWhenAskedAndShowTheirAge() {
        Monitor monitor = monitor(5, 60);
        run(monitor, 101, 10, 50);
        long readAt = now;
        for (int i = 0; i < 400; i++) {
            monitor.tickStarted(now);
            monitor.tickEnded(now + 10 * MS, false);
            now += 50 * MS;
        }
        assertEquals(10, monitor.world().orElseThrow().chunks());
        assertEquals((now - readAt) / 1e9, monitor.worldAge(now).toNanos() / 1e9, 0.1);
    }

    @Test
    void oneUnknownEntityCountMakesTheTotalUnknown() {
        assertEquals(5, world.entities().orElseThrow());
        assertTrue(new WorldReading(0, List.of(world.dimensions().get(0),
                new WorldReading.Dimension("b:b", 1, OptionalInt.empty(), 0))).entities().isEmpty());
    }

    @Test
    void entityTotalComesFromTheSecondFigure() {
        assertEquals(118, EntityTotals.parse("Chunks[S] W: 529 E: 120,118,40,529,529,0,0").orElseThrow());
        assertTrue(EntityTotals.parse("Chunks[S] W: 529").isEmpty());
        assertTrue(EntityTotals.parse("E: a,b,c").isEmpty());
    }

    @Test
    void thisJvmGivesSensibleReadings() {
        JvmReading real = new JvmProbe().get();
        assertTrue(real.heapUsed() > 0 && real.heapUsed() <= real.heapCommitted());
        assertTrue(real.cpu().isEmpty() || real.cpu().getAsDouble() <= 1);
        assertTrue(JvmProbe.total(List.of(3L, -1L), Long::longValue).isEmpty());
        assertEquals(5, JvmProbe.total(List.of(3L, 2L), Long::longValue).orElseThrow());
    }

    private static JvmReading jvm(OptionalDouble cpu, OptionalLong gcRuns) {
        return new JvmReading(100, 200, OptionalLong.of(400), 50, cpu, gcRuns, gcRuns);
    }
}
