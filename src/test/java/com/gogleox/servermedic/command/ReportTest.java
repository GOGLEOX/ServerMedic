package com.gogleox.servermedic.command;

import com.gogleox.servermedic.budget.WorkScheduler;
import com.gogleox.servermedic.config.ConfigParser;
import com.gogleox.servermedic.config.MedicConfig;
import com.gogleox.servermedic.incident.Severity;
import com.gogleox.servermedic.log.FailureLog;
import com.gogleox.servermedic.monitor.JvmReading;
import com.gogleox.servermedic.monitor.Monitor;
import com.gogleox.servermedic.monitor.WorldReading;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReportTest {
    private static final MedicConfig CONFIG = ConfigParser.parse(Map.of()).config().orElseThrow();
    private static final long MB = 1024 * 1024;
    private long now;

    private static Monitor monitor(JvmReading jvm, WorldReading world) {
        return new Monitor(Duration.ofSeconds(5), Duration.ofMinutes(60), () -> jvm, () -> world, e -> { });
    }

    /** Runs ticks that take {@code ms} each, starting as soon as possible but at least 50 ms apart. */
    private void run(Monitor monitor, int ticks, long ms) {
        for (int i = 0; i < ticks; i++) {
            monitor.tickStarted(now);
            monitor.tickEnded(now + ms * 1_000_000, true);
            now += Math.max(50, ms) * 1_000_000;
        }
    }

    private Map<String, String> after(int ticks, JvmReading jvm, WorldReading world) {
        Monitor monitor = monitor(jvm, world);
        run(monitor, ticks, 10);
        return Report.health(monitor, now, CONFIG, 4).stream()
                .collect(Collectors.toMap(Report.Line::label, Report.Line::value));
    }

    @Test
    void showsWarmingUpBeforeTheFirstSample() {
        Map<String, String> lines = after(10, null, null);
        assertEquals("warming up", lines.get("TPS"));
        lines.values().forEach(value -> assertTrue(value.startsWith("warming up"), value));
    }

    @Test
    void showsMeasuredValuesWithTheirCoverage() {
        Map<String, String> lines = after(1300,
                new JvmReading(512 * MB, 600 * MB, OptionalLong.of(2048 * MB), 100 * MB,
                        OptionalDouble.of(0.125), OptionalLong.of(9), OptionalLong.of(90)),
                new WorldReading(0, List.of(
                        new WorldReading.Dimension("a:a", 500, OptionalInt.of(40), 1),
                        new WorldReading.Dimension("b:b", 29, OptionalInt.of(2), 0))));

        assertEquals("20.0 (1m), 20.0 (5m), 20.0 (15m), only 1m so far", lines.get("TPS"));
        assertEquals("10.0 ms avg, 10.0 p95, 10.0 p99, 10.0 peak", lines.get("Tick (1m)"));
        assertEquals("512 of 2048 MB (25%), peak 512 MB", lines.get("Heap"));
        assertEquals("13% of 4 cores", lines.get("CPU (1m)"));
        assertTrue(lines.get("Loaded").startsWith("529 chunks, 42 entities in 2 dimensions, "));
    }

    @Test
    void missingValuesAreNotShownAsZero() {
        Map<String, String> lines = after(300,
                new JvmReading(512 * MB, 600 * MB, OptionalLong.empty(), 100 * MB,
                        OptionalDouble.empty(), OptionalLong.empty(), OptionalLong.empty()), null);

        assertEquals("N/A", lines.get("CPU (1m)"));
        assertEquals("N/A runs, N/A ms", lines.get("GC (1m)"));
        assertEquals("N/A", lines.get("Loaded"));
        assertTrue(lines.get("Heap").startsWith("512 MB, no limit set"));
    }

    @Test
    void overheadShowsModeAndLastFailure() {
        Monitor monitor = new Monitor(Duration.ofSeconds(5), Duration.ofMinutes(60), () -> null, null, e -> { });
        FailureLog failures = new FailureLog(() -> now);
        WorkScheduler scheduler = new WorkScheduler(1_000_000, 128, 1, 2, () -> now, failures::record);
        scheduler.reportFailure(new IllegalStateException());
        scheduler.update(0);

        Map<String, String> lines = Report.overhead(monitor, scheduler, failures, now, CONFIG.resources(),
                        Optional.of("no space")).stream()
                .collect(Collectors.toMap(Report.Line::label, Report.Line::value));
        assertTrue(lines.get("Mode").startsWith("DEGRADED, "));
        assertEquals("not working, no space", lines.get("Saving"));
        assertEquals("1, last IllegalStateException 0s ago", lines.get("Internal failures"));
        assertEquals("idle, 0 of 128 waiting, budget 1.0 ms per tick, 0 overruns", lines.get("Optional work"));
    }

    @Test
    void durationsUseTheTwoLargestUnits() {
        assertEquals("59s", Report.duration(Duration.ofSeconds(59)));
        assertEquals("5m", Report.duration(Duration.ofMinutes(5)));
        assertEquals("1m 1s", Report.duration(Duration.ofSeconds(61)));
        assertEquals("2h 3m", Report.duration(Duration.ofMinutes(123)));
        assertEquals("1d 1h", Report.duration(Duration.ofHours(25)));
    }

    @Test
    void statusNamesTheLimitThatWasCrossed() {
        assertEquals("good", statusAt(10).value());
        assertEquals(Severity.GOOD, statusAt(10).severity());
        assertEquals("warning, TPS below 18.0 and tick time above 50.0 ms", statusAt(60).value());
        assertEquals("critical, TPS below 15.0 and tick time above 75.0 ms", statusAt(100).value());
        assertEquals(Severity.CRITICAL, statusAt(100).severity());
    }

    private Report.Line statusAt(long ms) {
        Monitor monitor = monitor(null, null);
        run(monitor, 1300, ms);
        return Report.health(monitor, now, CONFIG, 4).get(0);
    }

    @Test
    void historyShowsWhenTheServerWasSlow() {
        Monitor monitor = monitor(null, null);
        run(monitor, 20 * 150, 10);
        run(monitor, 10 * 100, 100);
        run(monitor, 20 * 55, 10);

        List<Report.Line> lines = Report.history(monitor, now, 5, CONFIG);
        List<Report.Line> parts = lines.subList(lines.size() - 6, lines.size());
        assertEquals("5m to 4m 10s ago", parts.get(0).label());
        assertEquals("Last 50s", parts.get(5).label());
        assertEquals(Severity.GOOD, parts.get(0).severity());
        assertEquals(Severity.CRITICAL, parts.get(3).severity());
        assertEquals(Severity.GOOD, parts.get(5).severity());
        assertTrue(parts.get(5).value().startsWith("20.0 TPS, 10.0 ms avg"));
    }

    @Test
    void historySaysWhatItCovers() {
        Monitor monitor = monitor(null, null);
        assertEquals("warming up", Report.history(monitor, now, 1, CONFIG).get(0).value());

        run(monitor, 20 * 62, 10);
        List<Report.Line> lines = Report.history(monitor, now, 15, CONFIG);
        assertEquals("only 1m so far", lines.get(0).value());
        assertEquals("no data", lines.get(lines.size() - 6).value());
    }

    @Test
    void liveLineIsShortAndColored() {
        Monitor monitor = monitor(new JvmReading(512 * MB, 600 * MB, OptionalLong.of(2048 * MB), 1,
                OptionalDouble.empty(), OptionalLong.empty(), OptionalLong.empty()), null);
        assertEquals("Server Medic: warming up", Report.live(monitor, now, CONFIG).value());

        run(monitor, 300, 10);
        Report.Line line = Report.live(monitor, now, CONFIG);
        assertEquals("TPS 20.0 | Tick 10.0 ms | Peak 10.0 ms | Heap 25%", line.value());
        assertEquals(Severity.GOOD, line.severity());
    }

    @Test
    void dimensionsAreSortedByEntitiesAndSplitIntoPages() {
        List<WorldReading.Dimension> all = new ArrayList<>();
        for (int i = 0; i < 23; i++) {
            all.add(new WorldReading.Dimension("mod:d" + i, 1, OptionalInt.of(i), i == 22 ? 4 : 0));
        }
        all.add(new WorldReading.Dimension("mod:unknown", 1, OptionalInt.empty(), 0));
        List<Report.Line> lines = Report.dimensions(new WorldReading(0, all));

        assertEquals("mod:d22", lines.get(0).label());
        assertEquals("1 chunks, 22 entities, 4 force-loaded", lines.get(0).value());
        assertEquals("1 chunks, N/A entities", lines.get(23).value());

        Page<Report.Line> last = Page.of(lines, 3);
        assertEquals(4, last.items().size());
        assertEquals(3, last.total());
        assertNull(Page.of(lines, 4));
        assertNull(Page.of(lines, 0));
        assertEquals(1, Page.of(List.of(), 1).total());
    }
}
