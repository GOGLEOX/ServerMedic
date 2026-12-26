package com.gogleox.servermedic.incident;

import com.gogleox.servermedic.config.ConfigParser;
import com.gogleox.servermedic.config.MedicConfig;
import com.gogleox.servermedic.incident.Incident.Kind;
import com.gogleox.servermedic.incident.Incident.Levels;
import com.gogleox.servermedic.incident.Incident.State;
import com.gogleox.servermedic.monitor.WindowStats;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Queue;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IncidentsTest {
    private static final long STEP = Duration.ofSeconds(5).toNanos();
    private static final Instant START = Instant.parse("2026-06-01T00:00:00Z");
    private static final UUID ADMIN = new UUID(1, 2);

    @TempDir
    Path world;
    private final Queue<Runnable> disk = new ArrayDeque<>();
    private MedicConfig config = config(Map.of());
    private long now = 1;
    private Instant wall = START;
    private Incidents incidents;

    static Incident incident(long id, Kind kind, Severity severity, State state, int daysAgo) {
        Instant at = START.minus(Duration.ofDays(daysAgo));
        Levels levels = new Levels(12.5, 80, OptionalInt.of(40));
        return new Incident(id, new UUID(0, 1), kind, severity, state, at, at, Duration.ofSeconds(40),
                null, levels, 95.25, state == State.RECOVERED ? levels : null);
    }

    private static MedicConfig config(Map<String, Object> toml) {
        return ConfigParser.parse(toml).config().orElseThrow();
    }

    private Path folder() {
        return world.resolve("servermedic");
    }

    private Path file(String name) {
        return folder().resolve(name);
    }

    private void open() {
        incidents = new Incidents(folder(), disk::add, () -> wall, () -> now, config);
    }

    private void runDisk() {
        while (!disk.isEmpty()) {
            disk.poll().run();
        }
    }

    /** What a clean stop does, with the disk thread replaced by the queue here. */
    private void restart() {
        incidents.beforeStop();
        runDisk();
        incidents.finish();
        open();
    }

    private List<Event> run(int samples, double tps) {
        List<Event> events = new ArrayList<>();
        for (int i = 0; i < samples; i++) {
            now += STEP;
            wall = wall.plusSeconds(5);
            incidents.sample(now, new WindowStats(STEP, 100, tps, 10_000_000, 0, 0, 0, 0, 0,
                    OptionalDouble.empty(), 0, OptionalLong.empty(), OptionalLong.empty()), null, config);
            events.addAll(incidents.takeAlerts(now, config));
        }
        return events;
    }

    private void save(long nextId, Incident... all) throws IOException {
        Files.deleteIfExists(file(IncidentFile.NAME));
        new IncidentFile(file(IncidentFile.NAME)).append(List.of(all), nextId);
    }

    /** Loads incidents the way a command does, running the disk and server threads in between. */
    private List<Incident> load(List<Long> ids) {
        List<List<Incident>> result = new ArrayList<>();
        incidents.load(ids, Runnable::run, result::add);
        if (result.isEmpty()) {
            runDisk();
        }
        return result.get(0);
    }

    private List<Incident> all() {
        return load(incidents.ids());
    }

    private Incident find(long id) {
        return load(List.of(id)).get(0);
    }

    private static Incident past(long id) {
        return incident(id, Kind.LAG, Severity.WARNING, State.RECOVERED, 1);
    }

    @Test
    void healthyServerWritesNothing() {
        open();
        run(1000, 20);
        assertTrue(disk.isEmpty());
        assertFalse(Files.exists(folder()));
    }

    @Test
    void incidentSurvivesARestart() {
        open();
        assertEquals(1, run(10, 10).size());
        run(40, 20);
        Incident before = find(1);
        assertEquals(State.RECOVERED, before.state());
        restart();
        assertEquals(before, find(1));
        assertEquals(1, all().size());
    }

    @Test
    void openIncidentIsInterruptedByARestart() {
        open();
        run(10, 10);
        restart();
        Incident found = find(1);
        assertEquals(State.INTERRUPTED, found.state());
        assertEquals(Duration.ofSeconds(50), found.observed());
        assertTrue(incidents.open().isEmpty());

        // Healthy samples afterwards belong to the new run and say nothing about the old incident.
        assertTrue(run(50, 20).isEmpty());
        assertEquals(State.INTERRUPTED, find(1).state());
        run(6, 10);
        assertEquals(2, all().get(0).id());
    }

    @Test
    void openIncidentIsSavedOnceAMinuteInCaseOfACrash() {
        open();
        run(6, 10);
        runDisk();
        run(11, 10);
        assertTrue(disk.isEmpty());
        run(1, 10);
        assertEquals(1, disk.size());
        runDisk();
        open();
        assertEquals(Duration.ofSeconds(90), find(1).observed());
    }

    @Test
    void slowDiskOnlyEverHasOneWriteWaiting() {
        open();
        run(2000, 10);
        for (int i = 0; i < 100; i++) {
            incidents.setPreference(ADMIN, incidents.preference(ADMIN).withSubscribed(i % 2 == 0));
        }
        assertEquals(2, disk.size());
        restart();
        assertEquals(Duration.ofSeconds(10_000), find(1).observed());
        assertFalse(incidents.preference(ADMIN).subscribed());
    }

    @Test
    void diskFailureIsReportedAndRetried() throws IOException {
        open();
        Files.writeString(folder(), "a file where the folder should be");
        run(6, 10);
        runDisk();
        run(1, 10);
        assertTrue(incidents.storageProblem().isPresent());
        assertEquals(1, all().size());

        Files.delete(folder());
        run(5, 10);
        runDisk();
        run(1, 10);
        assertTrue(incidents.storageProblem().isEmpty());
        assertTrue(Files.exists(file(IncidentFile.NAME)));
    }

    @Test
    void damagedLinesCostOnlyThemselves() throws IOException {
        save(9, past(3), past(4), past(5));
        String text = Files.readString(file(IncidentFile.NAME));
        List<String> lines = new ArrayList<>(text.lines().toList());
        lines.set(2, "{\"id\":4,\"garbage");
        String damaged = String.join("\n", lines);
        Files.writeString(file(IncidentFile.NAME), damaged.substring(0, damaged.length() - 20));
        open();
        assertEquals(List.of(3L), all().stream().map(Incident::id).toList());
        assertTrue(incidents.historyDamaged());
        assertTrue(Files.exists(file(IncidentFile.NAME + ".damaged-1")));

        restart();
        assertFalse(incidents.historyDamaged());
        run(6, 10);
        assertEquals(9, all().get(0).id());
    }

    @Test
    void lostHeaderAndGarbageAreHandled() throws IOException {
        save(9, past(3));
        Files.writeString(file(IncidentFile.NAME), Files.readString(file(IncidentFile.NAME)).split("\n")[1]);
        open();
        assertEquals(1, all().size());

        byte[] noise = new byte[5000];
        new java.util.Random(1).nextBytes(noise);
        for (byte[] content : List.of(noise, new byte[0], "[".repeat(100_000).getBytes(), "null\n{}\n[]".getBytes())) {
            Files.write(file(IncidentFile.NAME), content);
            Files.write(file(PreferenceFile.NAME), content);
            open();
            assertTrue(all().isEmpty());
            assertTrue(incidents.historyDamaged());
            assertEquals(Preference.DEFAULT, incidents.preference(ADMIN));
        }
        assertTrue(Files.exists(file(IncidentFile.NAME + ".damaged-3")));
        assertFalse(Files.exists(file(IncidentFile.NAME + ".damaged-4")));
    }

    @Test
    void olderIncidentsAreReadFromDiskOnRequest() throws IOException {
        Incident[] many = new Incident[25];
        for (int i = 0; i < many.length; i++) {
            many[i] = past(i + 1);
        }
        save(26, many);
        open();
        assertEquals(25, incidents.ids().size());

        List<Incident> newest = new ArrayList<>();
        incidents.load(incidents.ids().subList(0, 10), Runnable::run, newest::addAll);
        assertEquals(25, newest.get(0).id());
        assertTrue(disk.isEmpty());

        List<Incident> older = new ArrayList<>();
        incidents.load(List.of(20L, 5L, 99L, 3L), Runnable::run, older::addAll);
        assertTrue(older.isEmpty());
        runDisk();
        assertEquals(List.of(past(20), past(5), past(3)), older);

        Files.delete(file(IncidentFile.NAME));
        List<List<Incident>> failed = new ArrayList<>();
        incidents.load(List.of(3L), Runnable::run, failed::add);
        runDisk();
        assertEquals(Collections.singletonList(null), failed);
    }

    @Test
    void fileIsRewrittenBeforeOutdatedLinesPileUp() throws IOException {
        open();
        long largest = 0;
        for (int i = 0; i < 400; i++) {
            run(12, 10);
            runDisk();
            largest = Math.max(largest, Files.size(file(IncidentFile.NAME)));
        }
        assertTrue(largest < 110 * 600, "size " + largest);
        restart();
        runDisk();
        assertEquals(2, Files.readAllLines(file(IncidentFile.NAME)).size());
        assertEquals(State.INTERRUPTED, find(1).state());
    }

    @Test
    void missingLineBreakAtTheEndIsRepaired() throws IOException {
        save(9, past(3), past(4));
        String text = Files.readString(file(IncidentFile.NAME));
        Files.writeString(file(IncidentFile.NAME), text.stripTrailing());
        open();
        run(6, 10);
        restart();
        assertFalse(incidents.historyDamaged());
        assertEquals(List.of(9L, 4L, 3L), incidents.ids());
        assertEquals(past(3), find(3));
    }

    @Test
    void brokenDiskHoldsBackOnlySoMuch() throws IOException {
        open();
        Files.writeString(folder(), "a file where the folder should be");
        for (int i = 0; i < 70; i++) {
            run(6, 10);
            run(12, 20);
            runDisk();
        }
        assertEquals(50, incidents.ids().size());
        assertEquals(70, all().get(0).id());
    }

    @Test
    void valuesOutOfRangeAreNotTrusted() throws IOException {
        save(9, past(3));
        String good = Files.readString(file(IncidentFile.NAME));
        for (String[] change : new String[][] {{"\"id\":3", "\"id\":-3"}, {"WARNING", "GOOD"},
                {"\"tps\":12.5", "\"tps\":-1"}, {"RECOVERED", "FINE"}, {"\"id\":3", "\"id\":" + Long.MAX_VALUE}}) {
            Files.writeString(file(IncidentFile.NAME), good.replace(change[0], change[1]));
            open();
            assertTrue(all().isEmpty(), change[1]);
        }
    }

    @Test
    void fileFromANewerVersionIsLeftAlone() throws IOException {
        Files.createDirectories(folder());
        String newer = "{\"schema\":2,\"next_id\":7}\n{\"something\":\"new\"}\n";
        Files.writeString(file(IncidentFile.NAME), newer);
        Files.writeString(file(PreferenceFile.NAME), "{\"schema\":2}");
        open();
        run(20, 10);
        incidents.setPreference(ADMIN, Preference.DEFAULT.withSubscribed(false));
        restart();
        assertEquals(newer, Files.readString(file(IncidentFile.NAME)));
        assertEquals("{\"schema\":2}", Files.readString(file(PreferenceFile.NAME)));
        assertTrue(incidents.storageProblem().orElseThrow().contains("newer version"));
    }

    @Test
    void linksAreNotFollowed() throws IOException {
        Path outside = Files.writeString(world.resolve("outside.txt"), "keep me");
        Files.createDirectories(folder());
        Files.createSymbolicLink(file(IncidentFile.NAME), outside);
        open();
        run(20, 10);
        restart();
        assertEquals("keep me", Files.readString(outside));
        assertTrue(incidents.storageProblem().isPresent());

        Path elsewhere = Files.createDirectory(world.resolve("elsewhere"));
        Files.delete(file(IncidentFile.NAME));
        Files.delete(folder());
        Files.createSymbolicLink(folder(), elsewhere);
        open();
        run(20, 10);
        restart();
        try (var files = Files.list(elsewhere)) {
            assertEquals(0, files.count());
        }
    }

    @Test
    void oldAndExcessIncidentsAreDropped() throws IOException {
        config = config(Map.of("incidents", Map.of("retention_days", 30, "maximum_records", 3)));
        save(9, incident(1, Kind.LAG, Severity.WARNING, State.RECOVERED, 31), past(2), past(3), past(4), past(5));
        open();
        assertEquals(List.of(5L, 4L, 3L), all().stream().map(Incident::id).toList());
        run(6, 10);
        assertEquals(List.of(9L, 5L, 4L), all().stream().map(Incident::id).toList());
    }

    @Test
    void settingTheClockForwardDoesntDeleteHistory() throws IOException {
        save(9, past(3));
        open();
        wall = wall.plus(Duration.ofDays(4000));
        run(6, 10);
        run(30, 20);
        assertEquals(2, all().size());
    }

    @Test
    void numbersAreNotReusedWhenTheHistoryIsLost() throws IOException {
        save(41, past(40));
        open();
        assertEquals(1, incidents.takeSummary(ADMIN).orElseThrow().count());
        restart();
        Files.delete(file(IncidentFile.NAME));
        open();
        run(6, 10);
        assertEquals(41, all().get(0).id());
        assertTrue(incidents.takeSummary(ADMIN).isPresent());
    }

    @Test
    void summaryComesOncePerIncidentEvenAfterARestart() throws IOException {
        save(6, past(3), incident(4, Kind.LAG, Severity.CRITICAL, State.RECOVERED, 1), past(5));
        open();
        Incidents.Summary summary = incidents.takeSummary(ADMIN).orElseThrow();
        assertEquals(3, summary.count());
        assertEquals(1, summary.critical());
        assertEquals(0, summary.deleted());
        assertTrue(incidents.takeSummary(ADMIN).isEmpty());
        restart();
        assertTrue(incidents.takeSummary(ADMIN).isEmpty());
        run(6, 10);
        assertEquals(1, incidents.takeSummary(ADMIN).orElseThrow().open());
        assertTrue(incidents.takeSummary(ADMIN).isEmpty());
    }

    @Test
    void summaryMentionsDeletedIncidents() throws IOException {
        save(3, past(1), past(2));
        open();
        incidents.takeSummary(ADMIN);
        restart();
        save(9, past(7), past(8));
        open();
        assertEquals(4, incidents.takeSummary(ADMIN).orElseThrow().deleted());
    }

    @Test
    void incidentSeenToTheEndIsNotSummedUpAgain() {
        open();
        run(6, 10);
        incidents.delivered(ADMIN);
        // The admin left before it was over, so it still belongs in the summary.
        run(30, 20);
        assertTrue(incidents.takeSummary(ADMIN).isPresent());
        run(30, 10);
        run(30, 20);
        incidents.delivered(ADMIN);
        assertTrue(incidents.takeSummary(ADMIN).isEmpty());
    }

    @Test
    void settingsDecideWhatAnAdminHears() {
        Incident warning = incident(1, Kind.LAG, Severity.WARNING, State.OPEN, 0);
        Incident critical = incident(1, Kind.LAG, Severity.CRITICAL, State.OPEN, 0);
        Preference all = Preference.DEFAULT;
        assertTrue(all.wants(new Event(Event.Type.OPENED, warning)));
        assertFalse(all.withSubscribed(false).wants(new Event(Event.Type.OPENED, critical)));
        assertFalse(all.withMinimum(Severity.CRITICAL).wants(new Event(Event.Type.OPENED, warning)));
        assertTrue(all.withMinimum(Severity.CRITICAL).wants(new Event(Event.Type.ESCALATED, critical)));
        assertFalse(all.withRead(1).wants(new Event(Event.Type.RECOVERED, warning)));
        assertTrue(all.withRead(1).wants(new Event(Event.Type.ESCALATED, critical)));
    }

    @Test
    void acknowledgingIsRememberedAndStaysSmall() throws IOException {
        config = config(Map.of("incidents", Map.of("maximum_records", 3)));
        save(9, past(6), past(7), past(8));
        open();
        incidents.acknowledge(ADMIN, 7);
        restart();
        assertTrue(incidents.preference(ADMIN).hasRead(7));
        assertFalse(incidents.preference(ADMIN).hasRead(8));
        assertEquals(2, incidents.takeSummary(ADMIN).orElseThrow().count());

        for (int i = 0; i < 5; i++) {
            run(6, 10);
            incidents.acknowledge(ADMIN, all().get(0).id());
            run(30, 20);
        }
        assertTrue(incidents.preference(ADMIN).acknowledged().size() <= 3);
        incidents.acknowledgeAll(ADMIN);
        assertTrue(incidents.preference(ADMIN).acknowledged().isEmpty());
        assertTrue(incidents.preference(ADMIN).hasRead(all().get(0).id()));
    }

    @Test
    void onlySoManyAdminsAreRemembered() {
        open();
        for (int i = 0; i < 600; i++) {
            incidents.setPreference(new UUID(9, i), Preference.DEFAULT.withSubscribed(false));
        }
        assertEquals(Preference.DEFAULT, incidents.preference(new UUID(9, 0)));
        assertFalse(incidents.preference(new UUID(9, 599)).subscribed());
    }

    @Test
    void turningIncidentsOffInterruptsTheOpenOne() {
        open();
        run(6, 10);
        config = config(Map.of("incidents", Map.of("enabled", false)));
        incidents.configure(config);
        assertEquals(State.INTERRUPTED, find(1).state());
        assertTrue(run(20, 10).isEmpty());
        assertEquals(1, all().size());
    }
}
