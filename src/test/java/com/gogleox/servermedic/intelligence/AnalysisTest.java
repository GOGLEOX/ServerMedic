package com.gogleox.servermedic.intelligence;

import com.gogleox.servermedic.config.MedicConfig;
import com.gogleox.servermedic.diagnostic.Spot;
import com.gogleox.servermedic.diagnostic.Tally;
import com.gogleox.servermedic.incident.Incident;
import com.gogleox.servermedic.incident.Severity;
import com.gogleox.servermedic.intelligence.Evidence.Seen;
import com.gogleox.servermedic.intelligence.Finding.Kind;
import com.gogleox.servermedic.monitor.Reading;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnalysisTest {
    private static final long SECOND = 1_000_000_000L;
    private static final long HEAP = 1000;
    private static final Instant WALL = Instant.parse("2026-01-01T12:00:00Z");

    private final List<Reading> readings = new ArrayList<>();
    private final List<Incident> incidents = new ArrayList<>();
    private long now = 5000 * SECOND;
    private Seen scan;

    /** What the next samples look like. */
    private double tps = 20;
    private double tick = 10;
    private double peak = 30;
    private long heap = 400;
    private long gc = 5;
    private double cpu = 0.2;
    private int entities = 500;
    private int chunks = 1000;
    private int players = 5;
    private boolean counting = true;

    private void minutes(double minutes) {
        for (int i = 0; i < minutes * 12; i++) {
            now += 5 * SECOND;
            readings.add(new Reading(now, 5 * SECOND, tps, tick, peak, OptionalLong.of(heap), OptionalDouble.of(cpu),
                    OptionalLong.of(gc), count(chunks), count(entities), count(players)));
        }
    }

    private OptionalInt count(int value) {
        return counting ? OptionalInt.of(value) : OptionalInt.empty();
    }

    private void slow() {
        tps = 12;
        tick = 82;
    }

    private Analysis.Result analyze() {
        return Analysis.of(new Evidence(now, WALL, Duration.ofSeconds(5), MedicConfig.safeFallback().alerts(),
                List.copyOf(readings), OptionalLong.of(HEAP), List.copyOf(incidents), scan));
    }

    private List<Kind> kinds() {
        return analyze().findings().stream().map(Finding::kind).toList();
    }

    private Finding find(Kind kind) {
        Optional<Finding> found = analyze().findings().stream().filter(f -> f.kind() == kind).findFirst();
        return found.orElseThrow(() -> new AssertionError(kind + " not in " + kinds()));
    }

    /** An incident that began and ended this long ago. Zero for the end means it is still open. */
    private Incident lag(long id, Duration began, Duration ended) {
        Incident.Levels levels = new Incident.Levels(12, 82, OptionalInt.empty());
        return new Incident(id, new UUID(0, 1), Incident.Kind.LAG, Severity.WARNING,
                ended.isZero() ? Incident.State.OPEN : Incident.State.RECOVERED, WALL.minus(began), WALL.minus(ended),
                began.minus(ended), null, levels, 100, ended.isZero() ? null : levels);
    }

    private static Seen seen(Duration age, int percent, Spot... spots) {
        return new Seen(age, percent, List.of(new Tally.Count("minecraft:item", 200)), List.of(spots), List.of());
    }

    private static Spot spot(int count, boolean ticking) {
        return new Spot("minecraft:overworld", -7, 1234, ticking, count, "minecraft:cow", count);
    }

    @Test
    void aHealthyServerHasNoFindings() {
        minutes(10);
        assertEquals(List.of(), kinds());
        assertTrue(analyze().basis().contains("9m of normal running"), analyze().basis());
    }

    @Test
    void saysSoWhenThereIsNotEnoughData() {
        assertTrue(analyze().basis().contains("no fresh measurement"));
        slow();
        minutes(0.5);
        assertEquals(List.of(), kinds());
        assertTrue(analyze().basis().contains("long enough"));
        now += 600 * SECOND;
        assertTrue(analyze().basis().contains("no fresh measurement"));
        assertEquals(List.of(), kinds());
    }

    @Test
    void withoutAnythingUsualOnlyTheLimitsCount() {
        slow();
        entities = 9000;
        minutes(1);
        assertEquals(List.of(Kind.SLOW_TICKS, Kind.UNEXPLAINED), kinds());
        assertEquals(Severity.CRITICAL, find(Kind.SLOW_TICKS).severity());
        assertEquals(Confidence.MODERATE, find(Kind.SLOW_TICKS).confidence());
        assertTrue(find(Kind.UNEXPLAINED).measured().contains("can't be compared"));
    }

    @Test
    void slowTicksWithMoreEntities() {
        minutes(10);
        slow();
        entities = 3000;
        minutes(1);
        assertEquals(List.of(Kind.SLOW_TICKS, Kind.MORE_ENTITIES), kinds());
        assertEquals(Confidence.HIGH, find(Kind.SLOW_TICKS).confidence());
        assertEquals("12.0 TPS and 82.0 ms per tick over the last 1m. Usual here: 20.0 TPS, 10.0 ms.",
                find(Kind.SLOW_TICKS).measured());
        assertEquals(Confidence.HIGH, find(Kind.MORE_ENTITIES).confidence());
        assertEquals("3000 entities, usually 500.", find(Kind.MORE_ENTITIES).measured());
        assertTrue(find(Kind.MORE_ENTITIES).meaning().contains("doesn't prove"));
    }

    @Test
    void morePlayersMakeOtherCountsHarderToJudge() {
        minutes(10);
        slow();
        entities = 3000;
        chunks = 4000;
        players = 20;
        minutes(1);
        assertEquals(Confidence.HIGH, find(Kind.MORE_PLAYERS).confidence());
        assertEquals(Confidence.MODERATE, find(Kind.MORE_ENTITIES).confidence());
        assertEquals(Confidence.MODERATE, find(Kind.MORE_CHUNKS).confidence());
        assertFalse(kinds().contains(Kind.UNEXPLAINED));
    }

    @Test
    void zeroBeforeIsHandled() {
        entities = 0;
        players = 0;
        minutes(10);
        slow();
        entities = 99;
        players = 2;
        minutes(1);
        assertEquals(List.of(Kind.SLOW_TICKS, Kind.UNEXPLAINED), kinds());
        readings.clear();
        entities = 0;
        tps = 20;
        tick = 10;
        minutes(10);
        slow();
        entities = 400;
        minutes(1);
        assertEquals("400 entities, usually 0.", find(Kind.MORE_ENTITIES).measured());
    }

    @Test
    void valuesThatAlwaysMoveAroundAreNotUnusual() {
        Random random = new Random(4);
        for (int i = 0; i < 40; i++) {
            entities = 500 + random.nextInt(3000);
            minutes(0.25);
        }
        slow();
        entities = 3400;
        minutes(1);
        assertFalse(kinds().contains(Kind.MORE_ENTITIES));
    }

    @Test
    void lagNeverBecomesWhatIsUsual() {
        minutes(5);
        slow();
        entities = 3000;
        minutes(20);
        assertEquals(Confidence.HIGH, find(Kind.SLOW_TICKS).confidence());
        assertEquals("3000 entities, usually 500.", find(Kind.MORE_ENTITIES).measured());
        // Samples inside an incident count as trouble even when they look fine themselves.
        readings.clear();
        tps = 20;
        tick = 10;
        entities = 3000;
        minutes(5);
        slow();
        minutes(1);
        incidents.add(lag(1, Duration.ofMinutes(6), Duration.ZERO));
        assertEquals(Confidence.MODERATE, find(Kind.SLOW_TICKS).confidence());
    }

    @Test
    void anInnocentCrowdIsNotAWarning() {
        minutes(10);
        scan = seen(Duration.ofMinutes(2), 100, spot(400, false), spot(300, true), spot(149, true));
        Finding found = find(Kind.CROWDED_CHUNK);
        assertEquals(Severity.NONE, found.severity());
        assertTrue(found.meaning().contains("harmless"));
        assertEquals(300, found.place().count());
        for (String text : List.of(found.summary(), found.measured(), found.meaning(), found.advice(), found.limits())) {
            assertFalse(text.contains("1234"), text);
        }
        scan = seen(Duration.ofMinutes(2), 100, spot(149, true));
        assertEquals(List.of(), kinds());
    }

    @Test
    void anOldOrPartialScanSaysSo() {
        minutes(10);
        slow();
        minutes(1);
        scan = seen(Duration.ofMinutes(30), 40, spot(300, true));
        assertEquals(Confidence.LOW, find(Kind.CROWDED_CHUNK).confidence());
        assertEquals(Severity.WARNING, find(Kind.CROWDED_CHUNK).severity());
        assertTrue(find(Kind.CROWDED_CHUNK).measured().contains("30m ago, which read 40%"));
        scan = seen(Duration.ofMinutes(61), 100, spot(300, true));
        assertEquals(List.of(Kind.SLOW_TICKS, Kind.UNEXPLAINED), kinds());
    }

    @Test
    void manyItemsAndArrows() {
        minutes(10);
        scan = new Seen(Duration.ofMinutes(1), 100, List.of(new Tally.Count("minecraft:item", 2000),
                new Tally.Count("minecraft:experience_orb", 999), new Tally.Count("minecraft:arrow", 300),
                new Tally.Count("minecraft:trident", 200), new Tally.Count("somemod:item", 5000)), List.of(), List.of());
        assertEquals(List.of(Kind.ITEMS, Kind.PROJECTILES), kinds());
    }

    @Test
    void fullMemoryAloneIsNotTheCause() {
        heap = 950;
        minutes(10);
        assertEquals(List.of(Kind.MEMORY), kinds());
        assertEquals(Severity.NONE, find(Kind.MEMORY).severity());
        assertTrue(find(Kind.MEMORY).meaning().contains("no sign of lag"));
        slow();
        minutes(1);
        assertTrue(kinds().contains(Kind.UNEXPLAINED));
        assertEquals(Severity.NONE, find(Kind.MEMORY).severity());
        gc = 1500;
        minutes(1);
        assertEquals(Severity.WARNING, find(Kind.MEMORY).severity());
        assertEquals("Memory cleanup ran for 30% of the last 1m.", find(Kind.MEMORY_CLEANUP).measured());
        assertFalse(kinds().contains(Kind.UNEXPLAINED));
    }

    @Test
    void lowTpsWithFastTicksIsNotBlamedOnTicks() {
        minutes(10);
        tps = 14;
        minutes(1);
        assertEquals("The server is slow between ticks", find(Kind.SLOW_TICKS).summary());
        assertEquals(Severity.CRITICAL, find(Kind.SLOW_TICKS).severity());
    }

    @Test
    void slowerThanUsualWithinTheLimitsIsOnlyWorthKnowing() {
        minutes(10);
        tick = 35;
        minutes(1);
        assertEquals(List.of(Kind.SLOW_TICKS), kinds());
        assertEquals(Severity.NONE, find(Kind.SLOW_TICKS).severity());
    }

    @Test
    void singleSlowTicks() {
        minutes(10);
        peak = 400;
        minutes(0.25);
        peak = 30;
        minutes(0.5);
        assertEquals(List.of(Kind.SPIKES), kinds());
        assertTrue(find(Kind.SPIKES).measured().contains("3 of 129 samples"), find(Kind.SPIKES).measured());
    }

    @Test
    void oldCountsAreUsedWithLowConfidenceWhileCountingIsStopped() {
        minutes(10);
        slow();
        entities = 3000;
        minutes(0.25);
        counting = false;
        minutes(3);
        assertEquals(Confidence.LOW, find(Kind.MORE_ENTITIES).confidence());
        assertTrue(find(Kind.MORE_ENTITIES).measured().contains("counted 3m ago"));
    }

    @Test
    void recurringLagWithAndWithoutARhythm() {
        minutes(10);
        incidents.add(lag(4, Duration.ofMinutes(20), Duration.ofMinutes(18)));
        incidents.add(lag(3, Duration.ofMinutes(51), Duration.ofMinutes(48)));
        assertEquals(List.of(), kinds());
        incidents.add(lag(2, Duration.ofMinutes(80), Duration.ofMinutes(78)));
        assertEquals("Lag keeps coming back", find(Kind.RECURRING).summary());
        incidents.add(lag(1, Duration.ofMinutes(110), Duration.ofMinutes(108)));
        assertEquals("Lag comes back about every 30m", find(Kind.RECURRING).summary());
        assertEquals(Confidence.HIGH, find(Kind.RECURRING).confidence());
        incidents.set(3, lag(1, Duration.ofMinutes(300), Duration.ofMinutes(290)));
        assertEquals(Confidence.MODERATE, find(Kind.RECURRING).confidence());
        incidents.replaceAll(i -> lag(i.id(), Duration.ofHours(30 + i.id()), Duration.ofHours(29)));
        assertEquals(List.of(), kinds());
    }

    @Test
    void comparesTheLastIncidentWithTheTimeBeforeIt() {
        minutes(5);
        slow();
        entities = 3000;
        minutes(2);
        tps = 20;
        tick = 10;
        entities = 500;
        minutes(3);
        incidents.add(lag(7, Duration.ofMinutes(5), Duration.ofMinutes(3)));
        assertEquals(List.of(Kind.LAST_INCIDENT), kinds());
        assertEquals("Incident 7 ended 3m ago. During it: 3000 entities, usually 500.",
                find(Kind.LAST_INCIDENT).measured());
        assertTrue(find(Kind.LAST_INCIDENT).meaning().contains("doesn't prove"));
    }

    @Test
    void theSameEvidenceGivesTheSameFindings() {
        minutes(10);
        slow();
        entities = 4000;
        chunks = 3000;
        gc = 900;
        cpu = 0.95;
        minutes(1);
        scan = seen(Duration.ofMinutes(2), 100, spot(500, true));
        assertEquals(analyze(), analyze());
        assertEquals(Kind.SLOW_TICKS, kinds().get(0));
        assertTrue(kinds().containsAll(List.of(Kind.CPU, Kind.MEMORY_CLEANUP, Kind.CROWDED_CHUNK, Kind.MORE_CHUNKS)));
        for (Finding finding : analyze().findings()) {
            String all = finding.toString().toLowerCase(java.util.Locale.ROOT);
            assertFalse(all.contains("caused by") || all.contains("because of"), all);
        }
    }
}
