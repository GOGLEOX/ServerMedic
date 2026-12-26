package com.gogleox.servermedic.incident;

import com.gogleox.servermedic.config.ConfigParser;
import com.gogleox.servermedic.config.MedicConfig.Alerts;
import com.gogleox.servermedic.incident.Incident.Kind;
import com.gogleox.servermedic.incident.Incident.Levels;
import com.gogleox.servermedic.incident.Incident.State;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Default limits: warning below 18 TPS or above 50 ms for 30 s, critical below 15 or above 75, 60 s to recover. */
class DetectorTest {
    private static final Alerts LIMITS = ConfigParser.parse(Map.of()).config().orElseThrow().alerts();
    private static final long STEP = Duration.ofSeconds(5).toNanos();

    private long now = 1;
    private Instant wall = Instant.parse("2026-01-01T00:00:00Z");
    private long nextId = 1;
    private Detector detector = new Detector(Kind.LAG, UUID.randomUUID(), () -> nextId++);
    private final List<Event> events = new ArrayList<>();

    private void run(int samples, double tps, double tick) {
        run(samples, new Levels(tps, tick, OptionalInt.empty()));
    }

    private void run(int samples, Levels levels) {
        for (int i = 0; i < samples; i++) {
            now += STEP;
            wall = wall.plusSeconds(5);
            Event event = detector.sample(new Sample(now, STEP, levels, levels.tick() * 2), wall, LIMITS);
            if (event != null) {
                events.add(event);
            }
        }
    }

    private void heap(int samples, int percent) {
        run(samples, new Levels(20, 5, OptionalInt.of(percent)));
    }

    private void good(int samples) {
        run(samples, 20, 10);
    }

    private List<Event.Type> types() {
        return events.stream().map(Event::type).toList();
    }

    @Test
    void shortSpikeIsNotAnIncident() {
        good(5);
        run(5, 5, 200);
        good(20);
        assertTrue(events.isEmpty());
        assertNull(detector.open());
    }

    @Test
    void sustainedLagOpensOnceAndRecoversOnce() {
        good(3);
        run(6, 16, 60);
        run(50, 16, 60);
        run(1, 15.5, 65);
        good(12);
        assertEquals(List.of(Event.Type.OPENED, Event.Type.RECOVERED), types());

        Incident closed = events.get(1).incident();
        assertEquals(1, closed.id());
        assertEquals(State.RECOVERED, closed.state());
        assertEquals(Severity.WARNING, closed.severity());
        assertEquals(Instant.parse("2026-01-01T00:00:15Z"), closed.startedAt());
        assertEquals(Duration.ofSeconds(57 * 5), closed.observed());
        assertEquals(closed.startedAt().plus(closed.observed()), closed.lastBadAt());
        assertEquals(20, closed.before().tps());
        assertEquals(15.5, closed.worst().tps());
        assertEquals(65, closed.worst().tick());
        assertEquals(130, closed.peakTick());
        assertEquals(10, closed.after().tick());
    }

    @Test
    void slowTicksAloneCountAsLagToo() {
        run(6, 19.9, 55);
        assertEquals(List.of(Event.Type.OPENED), types());
        assertNull(events.get(0).incident().before());
    }

    @Test
    void lagThatStartsCriticalOpensAsCritical() {
        run(6, 5, 200);
        assertEquals(Severity.CRITICAL, events.get(0).incident().severity());
    }

    @Test
    void sustainedWorseningEscalatesOnceAndKeepsTheWorstSeverity() {
        run(8, 16, 60);
        run(5, 5, 200);
        assertEquals(List.of(Event.Type.OPENED), types());
        run(1, 5, 200);
        run(10, 16, 60);
        run(10, 5, 200);
        good(12);
        assertEquals(List.of(Event.Type.OPENED, Event.Type.ESCALATED, Event.Type.RECOVERED), types());
        assertEquals(Severity.CRITICAL, events.get(2).incident().severity());
    }

    @Test
    void valuesJustInsideTheLimitDontEndIt() {
        run(6, 16, 60);
        run(40, 18.2, 49);
        assertNotNull(detector.open());
        good(11);
        run(1, 18.2, 49);
        good(11);
        assertNotNull(detector.open());
        good(1);
        assertNull(detector.open());
    }

    @Test
    void flappingStaysOneIncident() {
        run(6, 16, 60);
        for (int i = 0; i < 20; i++) {
            good(6);
            run(2, 16, 60);
        }
        assertEquals(List.of(Event.Type.OPENED), types());
    }

    @Test
    void timeNobodyMeasuredCountsForNothing() {
        run(5, 16, 60);
        now += Duration.ofMinutes(10).toNanos();
        run(5, 16, 60);
        assertTrue(events.isEmpty());
        run(1, 16, 60);
        assertEquals(1, events.size());

        good(11);
        now += Duration.ofMinutes(10).toNanos();
        good(11);
        assertNotNull(detector.open());
        good(1);
        assertEquals(State.RECOVERED, events.get(1).incident().state());
        assertEquals(Duration.ofSeconds(30), events.get(1).incident().observed());
    }

    @Test
    void clockChangesDontAffectDurations() {
        run(4, 16, 60);
        wall = wall.minus(Duration.ofDays(400));
        run(2, 16, 60);
        assertEquals(1, events.size());
        assertEquals(Duration.ofSeconds(30), events.get(0).incident().observed());
    }

    @Test
    void highHeapIsAWarningAndMissingReadingsPauseIt() {
        detector = new Detector(Kind.MEMORY, UUID.randomUUID(), () -> nextId++);
        heap(5, 90);
        run(1, 20, 5);
        heap(5, 90);
        assertTrue(events.isEmpty());
        heap(20, 99);
        assertEquals(List.of(Event.Type.OPENED), types());
        assertEquals(Severity.WARNING, detector.open().severity());

        run(50, 20, 5);
        assertNotNull(detector.open());
        heap(20, 82);
        assertNotNull(detector.open());
        heap(12, 50);
        assertEquals(List.of(Event.Type.OPENED, Event.Type.RECOVERED), types());
        assertEquals(99, events.get(1).incident().worst().heapPercent().getAsInt());
    }

    @Test
    void recoveryIsPossibleWithAWarningLimitNearTwenty() {
        Alerts strict = ConfigParser.parse(Map.of("alerts", Map.of("warning_tps", 19.8))).config().orElseThrow().alerts();
        Event last = null;
        for (int i = 0; i < 18; i++) {
            now += STEP;
            Levels levels = new Levels(i < 6 ? 19 : 19.9, 10, OptionalInt.empty());
            Event event = detector.sample(new Sample(now, STEP, levels, 10), wall, strict);
            last = event == null ? last : event;
        }
        assertEquals(Event.Type.RECOVERED, last.type());
    }

    @Test
    void interruptingMakesNoClaimAboutTheEnd() {
        assertNull(detector.interrupt());
        run(6, 16, 60);
        Incident last = detector.interrupt();
        assertEquals(State.INTERRUPTED, last.state());
        assertNull(last.after());
        assertNull(detector.open());
    }
}
