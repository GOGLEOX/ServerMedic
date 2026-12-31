package com.gogleox.servermedic.remediation;

import com.gogleox.servermedic.budget.WorkScheduler;
import com.gogleox.servermedic.config.ConfigParser;
import com.gogleox.servermedic.config.MedicConfig;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.stream.Stream;

import static com.gogleox.servermedic.remediation.FakeRealm.WORLD;
import static com.gogleox.servermedic.remediation.FakeRealm.item;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OperationsTest {
    private static final Area EVERYWHERE = Area.dimension(WORLD);

    @TempDir
    Path world;
    private final FakeRealm realm = new FakeRealm();
    private final Queue<Runnable> disk = new ArrayDeque<>();
    private final List<RuntimeException> errors = new ArrayList<>();
    private final List<Execution> ended = new ArrayList<>();
    private boolean diskFull;
    private boolean allowed = true;
    private long now = Duration.ofDays(1).toNanos();
    private MedicConfig config = config(Map.of());
    private WorkScheduler scheduler = scheduler();
    private Operations operations;
    private Plan plan;

    private final Operator admin = new Operator("player:1", () -> allowed);
    private final Operator other = new Operator("player:2", () -> true);

    private static MedicConfig config(Map<String, Object> remediation) {
        return ConfigParser.parse(Map.of("remediation", remediation)).config().orElseThrow();
    }

    private WorkScheduler scheduler() {
        return new WorkScheduler(1_000_000, 16, 50, 75, () -> now, errors::add);
    }

    private void open() {
        operations = new Operations(world.resolve("servermedic"), task -> {
            if (diskFull) {
                throw new RejectedExecutionException();
            }
            disk.add(task);
        }, realm, () -> scheduler, () -> now, JsonObject::new, errors::add, config);
    }

    private void tick() {
        now += Duration.ofMillis(50).toNanos();
        operations.update();
        scheduler.run(0);
    }

    private void writeDisk() {
        while (!disk.isEmpty()) {
            disk.poll().run();
        }
    }

    /** Lets everything run until nothing is left to do. */
    private void settle() {
        for (int i = 0; i < 100; i++) {
            writeDisk();
            tick();
        }
    }

    private Plan preview(Operator who, Category category, Area area, Filter filter) throws Refused {
        plan = null;
        operations.preview(who, category, area, filter, (preview, result) -> plan = result);
        settle(1);
        return plan;
    }

    private void settle(int ticks) {
        for (int i = 0; i < ticks; i++) {
            tick();
        }
    }

    private Plan preview() throws Refused {
        return preview(admin, Category.ITEMS, EVERYWHERE, Filter.NONE);
    }

    private Execution confirm(Plan confirmed) throws Refused {
        return operations.confirm(admin, confirmed.token(), true, ended::add);
    }

    private void items(int count) {
        for (int i = 0; i < count; i++) {
            realm.add(item(i % 16, i % 7));
        }
    }

    private List<JsonObject> audit() throws IOException {
        Path folder = world.resolve("servermedic/audit");
        List<JsonObject> lines = new ArrayList<>();
        if (Files.exists(folder)) {
            List<Path> files;
            try (Stream<Path> found = Files.list(folder)) {
                files = found.filter(file -> file.toString().endsWith(".jsonl")).sorted().toList();
            }
            for (Path file : files) {
                Files.readAllLines(file).stream().skip(1)
                        .forEach(line -> lines.add(JsonParser.parseString(line).getAsJsonObject()));
            }
        }
        return lines;
    }

    private JsonObject lastLine() throws IOException {
        List<JsonObject> lines = audit();
        return lines.get(lines.size() - 1);
    }

    private String refusal(Refusable action) {
        return assertThrows(Refused.class, action::run).getMessage();
    }

    private interface Refusable {
        void run() throws Refused;
    }

    @Test
    void nothingIsWrittenUntilSomethingHappens() throws Refused {
        open();
        items(3);
        assertEquals(3, preview().candidates().size());
        assertNotNull(plan.token());
        settle();
        assertEquals(3, realm.entities.size());
        assertFalse(Files.exists(world.resolve("servermedic")));
    }

    @Test
    void theIntentIsOnDiskBeforeAnythingIsRemoved() throws Exception {
        open();
        items(5);
        Execution execution = confirm(preview());
        settle(10);
        assertEquals(5, realm.entities.size());
        assertEquals(List.of(), audit());

        realm.onRemove = id -> {
            try {
                assertEquals("intent", AuditFile.kind(lastLine()));
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        };
        writeDisk();
        settle();
        assertEquals(Execution.State.COMPLETED, execution.state());
        assertEquals(0, realm.entities.size());
        assertEquals(5, realm.removed.size());
        assertEquals("outcome", AuditFile.kind(lastLine()));
        assertEquals(5, lastLine().get("removed").getAsInt());
        assertEquals("completed", lastLine().get("state").getAsString());
        assertEquals(1, ended.size());
        assertEquals(List.of(), errors);
    }

    @Test
    void aTokenWorksOnceForItsOwnerOnly() throws Exception {
        open();
        items(2);
        Plan mine = preview();
        assertThrows(Refused.class, () -> operations.confirm(other, mine.token(), true, ended::add));
        assertThrows(Refused.class, () -> operations.confirm(admin, mine.token(), false, ended::add));
        assertThrows(Refused.class, () -> operations.confirm(admin, "wrong", true, ended::add));
        confirm(mine);
        assertThrows(Refused.class, () -> confirm(mine));
        settle();
        assertThrows(Refused.class, () -> confirm(mine));
        settle();
        assertEquals(2, realm.removed.size());
        assertEquals(5, audit().stream().filter(line -> AuditFile.kind(line).equals("refused")).count());
    }

    @Test
    void guessingDoesNotFillTheLog() throws Exception {
        open();
        for (int i = 0; i < 100; i++) {
            assertThrows(Refused.class, () -> operations.confirm(admin, "guess", true, ended::add));
        }
        settle();
        assertEquals(10, audit().size());
    }

    @Test
    void tokensExpire() throws Refused {
        open();
        items(1);
        Plan mine = preview();
        now += Duration.ofSeconds(31).toNanos();
        assertThrows(Refused.class, () -> confirm(mine));
        settle();
        assertEquals(1, realm.entities.size());
    }

    @Test
    void aReloadDropsEveryPlan() throws Refused {
        open();
        items(1);
        Plan mine = preview();
        operations.configure(config);
        assertThrows(Refused.class, () -> confirm(mine));
    }

    @Test
    void aReloadEndsWhatWaitsForTheDisk() throws Exception {
        open();
        items(1);
        Execution execution = confirm(preview());
        operations.configure(config);
        settle();
        assertEquals(Execution.State.CANCELLED, execution.state());
        assertEquals(1, realm.entities.size());
        assertEquals("cancelled", lastLine().get("state").getAsString());
        assertEquals(2, audit().size());
    }

    @Test
    void whoLosesPermissionLosesTheOperation() throws Refused {
        config = config(Map.of("maximum_entities_per_tick", 10));
        open();
        items(50);
        Execution execution = confirm(preview());
        writeDisk();
        settle(2);
        assertEquals(20, realm.removed.size());
        allowed = false;
        settle();
        assertEquals(20, realm.removed.size());
        assertEquals(Execution.State.STOPPED, execution.state());
    }

    @Test
    void permissionIsCheckedAgainOnConfirming() throws Refused {
        open();
        items(1);
        Plan mine = preview();
        allowed = false;
        assertThrows(Refused.class, () -> confirm(mine));
        allowed = true;
        assertThrows(Refused.class, () -> confirm(mine));
    }

    @Test
    void onlyThePreviewedOnesGo() throws Refused {
        open();
        items(3);
        Execution execution = confirm(preview());
        items(4);
        settle();
        assertEquals(3, execution.removed());
        assertEquals(4, realm.entities.size());
    }

    @Test
    void whateverChangedSinceIsSkipped() throws Refused {
        open();
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            ids.add(realm.add(item(i, 0)));
        }
        UUID unloading = realm.add(item(80, 80));
        Area radius = Area.radius(WORLD, 0, 64, 0, 128);
        Execution execution = confirm(preview(admin, Category.ITEMS, radius, Filter.NONE));
        Facts f = item(0, 0);
        realm.entities.remove(ids.get(0));
        realm.entities.put(ids.get(1), new Facts(f.category(), f.type(), f.item(), "minecraft:dirt*2", 1, 64, 1, f.age(), 99, f.seen()));
        realm.entities.put(ids.get(2), new Facts(f.category(), f.type(), f.item(), f.mark(), 1, 64, 1, 5, 99, f.seen()));
        realm.entities.put(ids.get(3), new Facts(f.category(), f.type(), f.item(), f.mark(), 1, 64, 1, f.age(), 5, f.seen()));
        realm.entities.put(ids.get(4), new Facts(f.category(), f.type(), f.item(), f.mark(), 1, 500, 1, f.age(), 99, f.seen()));
        realm.loaded.remove(FakeRealm.key(5, 5));
        settle();
        assertEquals(List.of(ids.get(5)), realm.removed);
        assertEquals(Map.of("gone or unloaded", 2, "changed since the preview", 1, "not old enough", 1,
                "close to a player", 1, "moved out of the area", 1), execution.skipped());
        assertEquals(7, execution.processed());
        assertTrue(realm.entities.containsKey(unloading));
    }

    @Test
    void everyLimitHolds() throws Refused {
        config = config(Map.of("maximum_entities_per_tick", 5, "maximum_entities_per_operation", 20,
                "maximum_entities_per_hour", 30));
        open();
        items(100);
        Execution first = confirm(preview());
        assertEquals(20, plan.candidates().size());
        assertNotNull(plan.partial());
        writeDisk();
        int before = 0;
        for (int i = 0; i < 6; i++) {
            tick();
            assertTrue(realm.removed.size() - before <= 5);
            before = realm.removed.size();
        }
        assertEquals(20, first.removed());

        // Only ten are left for this hour, and a plan made before doesn't get around that.
        assertEquals(10, preview().candidates().size());
        confirm(plan);
        settle();
        assertEquals(30, realm.removed.size());
        assertTrue(refusal(this::preview).contains("per hour"));

        now += Duration.ofMinutes(61).toNanos();
        assertEquals(20, preview().candidates().size());
    }

    @Test
    void plansCannotAddUpToMoreThanAnHourAllows() throws Refused {
        config = config(Map.of("maximum_entities_per_tick", 5, "maximum_entities_per_operation", 20,
                "maximum_entities_per_hour", 30));
        open();
        items(100);
        Plan mine = preview();
        Plan theirs = preview(other, Category.ITEMS, EVERYWHERE, Filter.NONE);
        confirm(mine);
        assertTrue(refusal(() -> operations.confirm(other, theirs.token(), true, ended::add)).contains("still running"));
        settle(5);
        writeDisk();
        settle(5);
        assertEquals(20, realm.removed.size());
        assertTrue(refusal(() -> operations.confirm(other, theirs.token(), true, ended::add)).contains("per hour"));
    }

    @Test
    void cancellingStopsTheRestOnly() throws Exception {
        config = config(Map.of("maximum_entities_per_tick", 10));
        open();
        items(50);
        Execution execution = confirm(preview());
        writeDisk();
        settle(2);
        operations.cancel(execution.plan().id());
        settle();
        assertEquals(20, realm.removed.size());
        assertEquals(30, realm.entities.size());
        assertEquals("cancelled", lastLine().get("state").getAsString());
        assertEquals(20, lastLine().get("removed").getAsInt());
        assertThrows(Refused.class, () -> operations.cancel(execution.plan().id()));
        // The next one isn't held up by it.
        confirm(preview());
        settle();
        assertEquals(50, realm.removed.size());
    }

    @Test
    void anErrorEndsTheOperation() throws Exception {
        open();
        items(10);
        realm.onRemove = id -> {
            if (realm.removed.size() == 3) {
                throw new IllegalStateException("a mod did this");
            }
        };
        Execution execution = confirm(preview());
        settle();
        assertEquals(3, realm.removed.size());
        assertEquals(Execution.State.FAILED, execution.state());
        assertEquals(1, execution.failed());
        assertEquals(1, errors.size());
        assertEquals("failed", lastLine().get("state").getAsString());
        assertEquals(4, operations.usedThisHour());
    }

    @Test
    void withoutAnAuditLogNothingIsRemoved() throws Refused {
        open();
        items(2);
        Plan mine = preview();
        diskFull = true;
        Execution execution = confirm(mine);
        settle();
        assertEquals(Execution.State.FAILED, execution.state());
        assertEquals(2, realm.entities.size());
        assertTrue(refusal(this::preview).contains("audit log"));

        diskFull = false;
        now += Duration.ofMinutes(10).toNanos();
        settle();
        confirm(preview());
        settle();
        assertEquals(0, realm.entities.size());
    }

    @Test
    void aResultThatCannotBeSavedIsSavedLater() throws Exception {
        open();
        items(2);
        confirm(preview());
        writeDisk();
        diskFull = true;
        settle();
        assertEquals(0, realm.entities.size());
        assertEquals("intent", AuditFile.kind(lastLine()));
        assertNotNull(operations.blocked());
        diskFull = false;
        now += Duration.ofMinutes(10).toNanos();
        settle();
        assertEquals("outcome", AuditFile.kind(lastLine()));
        assertNull(operations.blocked());
    }

    @Test
    void aCrashIsRecordedAndNotRepeated() throws Exception {
        open();
        items(20);
        confirm(preview());
        writeDisk();
        // The server dies here. The next start finds an intent without a result.
        scheduler = scheduler();
        open();
        settle();
        assertEquals(20, realm.entities.size());
        assertEquals("interrupted", lastLine().get("state").getAsString());
        assertFalse(lastLine().has("removed"));
        assertEquals(20, operations.usedThisHour());
        assertNull(operations.blocked());

        disk.clear();
        open();
        settle();
        assertEquals(2, audit().size());
        assertEquals(20, preview().candidates().size());
        assertEquals(2, plan.id());
    }

    @Test
    void theHourSurvivesARestart() throws Refused {
        open();
        items(30);
        confirm(preview());
        settle();
        open();
        assertEquals(30, operations.usedThisHour());
        now += Duration.ofMinutes(61).toNanos();
        assertEquals(0, operations.usedThisHour());
    }

    @Test
    void stoppingEndsEverythingAndSurvivesARestart() throws Exception {
        config = config(Map.of("maximum_entities_per_tick", 10));
        open();
        items(50);
        Plan theirs = preview(other, Category.ITEMS, EVERYWHERE, Filter.NONE);
        Execution execution = confirm(preview());
        writeDisk();
        settle(1);
        operations.stop(admin);
        settle();
        assertEquals(10, realm.removed.size());
        assertEquals(Execution.State.CANCELLED, execution.state());
        assertThrows(Refused.class, () -> operations.confirm(other, theirs.token(), true, ended::add));
        assertThrows(Refused.class, this::preview);

        open();
        assertThrows(Refused.class, this::preview);
        List<String> problems = new ArrayList<>();
        operations.resume(admin, problems::add);
        settle();
        assertEquals(1, problems.size());
        assertNull(problems.get(0));
        assertEquals(40, realm.entities.size());
        assertEquals(40, preview().candidates().size());
        open();
        assertNull(operations.blocked());
    }

    @Test
    void resumingNeedsPermissionAtTheEndToo() throws Refused {
        open();
        operations.stop(admin);
        settle();
        List<String> problems = new ArrayList<>();
        operations.resume(admin, problems::add);
        allowed = false;
        settle();
        assertNotNull(problems.get(0));
        assertNotNull(operations.blocked());
    }

    private void damagedLog(String tail) throws Exception {
        open();
        items(2);
        confirm(preview());
        settle();
        Path file = world.resolve("servermedic/audit/audit-000001.jsonl");
        Files.writeString(file, Files.readString(file) + tail);
    }

    @Test
    void aDamagedLogStopsRemovalsUntilTheOwnerSaysSo() throws Exception {
        damagedLog("{\"event\":\"int");
        items(2);
        open();
        assertTrue(refusal(this::preview).contains("could not be read"));
        assertTrue(Files.exists(world.resolve("servermedic/audit/audit-000001.jsonl.damaged-1")));
        settle();
        assertEquals(2, audit().size());
        // It has been repaired, but another restart still doesn't release it.
        open();
        assertNotNull(operations.blocked());
        operations.resume(admin, problem -> assertNull(problem));
        settle();
        assertNull(operations.blocked());
        // How much was removed lately isn't certain, so the hour counts as used.
        assertTrue(refusal(this::preview).contains("per hour"));
        now += Duration.ofMinutes(61).toNanos();
        assertEquals(2, preview().candidates().size());
    }

    @Test
    void aMissingLogStopsRemovals() throws Exception {
        damagedLog("");
        Files.delete(world.resolve("servermedic/audit/audit-000001.jsonl"));
        open();
        assertTrue(operations.blocked().contains("missing"));
    }

    @Test
    void aMissingStateFileStopsRemovals() throws Exception {
        damagedLog("");
        Files.delete(world.resolve("servermedic/remediation.json"));
        open();
        assertTrue(operations.blocked().contains("missing"));
    }

    @Test
    void aDamagedStateFileStopsRemovals() throws Exception {
        damagedLog("");
        Files.writeString(world.resolve("servermedic/remediation.json"), "{");
        open();
        assertNotNull(operations.blocked());
        assertTrue(Files.exists(world.resolve("servermedic/remediation.json.damaged-1")));
    }

    @Test
    void filesOfANewerVersionAreLeftAlone() throws Exception {
        damagedLog("");
        Path file = world.resolve("servermedic/audit/audit-000001.jsonl");
        Files.writeString(file, Files.readString(file).replace("\"schema\":1", "\"schema\":2"));
        byte[] before = Files.readAllBytes(file);
        open();
        assertNotNull(operations.blocked());
        operations.resume(admin, problem -> assertNotNull(problem));
        settle();
        assertNotNull(operations.blocked());
        operations.beforeStop();
        operations.finish();
        assertEquals(new String(before), Files.readString(file));
    }

    @Test
    void aLogDeletedWhileRunningIsNoticed() throws Exception {
        damagedLog("");
        items(1);
        Plan mine = preview();
        Files.delete(world.resolve("servermedic/audit/audit-000001.jsonl"));
        Execution execution = confirm(mine);
        settle();
        assertEquals(Execution.State.FAILED, execution.state());
        assertEquals(1, realm.entities.size());

        List<String> problems = new ArrayList<>();
        operations.resume(admin, problems::add);
        settle();
        assertTrue(problems.get(0).contains("missing"));
        operations.resume(admin, problems::add);
        settle();
        assertNull(problems.get(1));
        assertNull(operations.blocked());
    }

    @Test
    void stoppingTheServerSavesAPartialResult() throws Exception {
        config = config(Map.of("maximum_entities_per_tick", 10));
        open();
        items(50);
        confirm(preview());
        writeDisk();
        settle(1);
        operations.beforeStop();
        scheduler.close();
        writeDisk();
        operations.finish();
        assertEquals("cancelled", lastLine().get("state").getAsString());
        assertEquals(10, lastLine().get("removed").getAsInt());
        assertEquals("the server stopped", lastLine().get("reason").getAsString());
    }

    @Test
    void previewsReportGapsAndNeverOfferNothing() throws Refused {
        open();
        assertNull(preview().token());
        assertNull(plan.partial());
        items(1);
        preview(admin, Category.ITEMS, Area.radius(WORLD, 8, 64, 8, 20), Filter.NONE);
        assertEquals("8 of 9 chunks aren't loaded", plan.partial());
        assertEquals(1, plan.candidates().size());
        realm.add(FakeRealm.mob("minecraft:zombie", Protection.NAMED));
        preview(admin, Category.MOBS, EVERYWHERE, Filter.NONE);
        assertEquals(Map.of(Protection.NAMED, 1), plan.kept());
        assertNull(plan.token());
    }

    @Test
    void aBusyServerEndsTheWaitWithoutRemovingAnything() throws Refused {
        open();
        items(1);
        Execution execution = confirm(preview());
        writeDisk();
        scheduler.update(100);
        for (int i = 0; i < 31 * 20; i++) {
            tick();
        }
        assertEquals(Execution.State.STOPPED, execution.state());
        assertEquals(1, realm.entities.size());
        plan = null;
        boolean[] told = {false};
        operations.preview(admin, Category.ITEMS, EVERYWHERE, Filter.NONE, (preview, result) -> {
            told[0] = result == null && preview.failure() != null;
        });
        settle(31 * 20);
        assertTrue(told[0]);
    }

    @Test
    void aStuckDiskEndsTheOperationToo() throws Refused {
        open();
        items(1);
        Execution execution = confirm(preview());
        settle(31 * 20);
        assertEquals(Execution.State.STOPPED, execution.state());
        settle();
        assertEquals(1, realm.entities.size());
    }

    @Test
    void aNewPreviewReplacesTheOldOne() throws Refused {
        open();
        items(1);
        Plan old = preview();
        preview();
        assertThrows(Refused.class, () -> confirm(old));
        for (int i = 3; i < 6; i++) {
            preview(new Operator("player:" + i, () -> true), Category.ITEMS, EVERYWHERE, Filter.NONE);
        }
        assertThrows(Refused.class, () -> preview(other, Category.ITEMS, EVERYWHERE, Filter.NONE));
    }

    @Test
    void chunksAreReleasedOnlyIfStillRegistered() throws Exception {
        open();
        Area chunk = Area.chunk(WORLD, 3, 4);
        assertThrows(Refused.class, () -> operations.planUnforce(admin, chunk));
        realm.forced.add(FakeRealm.key(3, 4));
        Plan first = operations.planUnforce(admin, chunk);
        assertThrows(Refused.class, () -> operations.confirm(admin, first.token(), true, ended::add));
        operations.confirm(admin, first.token(), false, ended::add);
        settle();
        assertTrue(realm.forced.isEmpty());
        assertEquals("completed", lastLine().get("state").getAsString());

        realm.forced.add(FakeRealm.key(3, 4));
        Execution second = operations.confirm(admin, operations.planUnforce(admin, chunk).token(), false, ended::add);
        realm.forced.clear();
        settle();
        assertEquals(Execution.State.STOPPED, second.state());
        assertEquals(0, operations.usedThisHour());
    }

    @Test
    void savingHasACooldownAndRespectsBackups() throws Refused {
        open();
        realm.saveProblem = "saving is turned off";
        assertThrows(Refused.class, () -> operations.planSave(admin));
        realm.saveProblem = null;
        operations.confirm(admin, operations.planSave(admin).token(), false, ended::add);
        settle();
        assertEquals(1, realm.saves);
        assertTrue(refusal(() -> operations.planSave(admin)).contains("seconds"));
        now += Duration.ofMinutes(5).toNanos();
        operations.planSave(admin);
    }

    @Test
    void turnedOffMeansOff() {
        config = config(Map.of("enabled", false));
        open();
        assertThrows(Refused.class, this::preview);
        assertThrows(Refused.class, () -> operations.planSave(admin));
    }

    @Test
    void historyPagesGoFromNewestToOldest() throws Exception {
        open();
        for (int i = 0; i < 13; i++) {
            items(1);
            confirm(preview());
            settle();
        }
        AuditFile.Entries[] page = {null};
        operations.history(10, 10, entries -> page[0] = entries);
        settle();
        assertEquals(13, page[0].total());
        assertEquals(List.of(3L, 2L, 1L), page[0].shown().stream().map(entry -> AuditFile.id(entry.entry())).toList());
        assertEquals(1, page[0].shown().get(0).outcome().get("removed").getAsInt());
    }

    @Test
    void oldFilesGoAsAWhole() throws Exception {
        AuditFile file = new AuditFile(world.resolve("audit"));
        file.limits(100, 30);
        file.open(Instant.now());
        AuditLines lines = new AuditLines(new UUID(0, 1));
        lines.configure("", 0);
        Instant start = Instant.parse("2026-01-01T00:00:00Z");
        for (int i = 0; i < 205; i++) {
            file.append(List.of(lines.event("test", "console", String.valueOf(i), start)));
        }
        assertEquals(21, file.newest());
        assertEquals(95, file.entries(0, 10).total());
        assertEquals("204", file.entries(0, 10).shown().get(0).entry().get("reason").getAsString());
        assertEquals("194", file.entries(10, 1).shown().get(0).entry().get("reason").getAsString());
        assertEquals(95, file.entries(0, 1).total());
        assertNull(new AuditFile(world.resolve("audit")).open(start).problem());

        file.append(List.of(lines.event("test", "console", "later", start.plus(Duration.ofDays(31)))));
        assertEquals(1, file.entries(0, 10).total());
    }
}
