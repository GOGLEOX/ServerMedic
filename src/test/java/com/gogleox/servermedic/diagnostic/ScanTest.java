package com.gogleox.servermedic.diagnostic;

import com.gogleox.servermedic.budget.WorkScheduler;
import com.gogleox.servermedic.config.ConfigParser;
import com.gogleox.servermedic.config.MedicConfig;
import com.gogleox.servermedic.diagnostic.Scan.Scope;
import com.gogleox.servermedic.diagnostic.Scan.State;
import com.gogleox.servermedic.diagnostic.WorldReader.Found;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScanTest {
    private static final String OVERWORLD = "minecraft:overworld";
    private static final String NETHER = "minecraft:the_nether";

    private record Thing(int id, String type) {
    }

    /** A world in a map. Block entities have negative IDs. */
    private final Map<String, List<Thing>> world = new HashMap<>();
    private final LoadedChunks loaded = new LoadedChunks();
    private final List<Scan> ended = new ArrayList<>();
    private long now;
    private long cost = 1;
    private int nextEntity = 1;
    private MedicConfig config = config(Map.of());
    private final WorkScheduler scheduler =
            new WorkScheduler(1000, 8, 1e6, 2e6, () -> now, e -> { throw e; });

    private final Scans scans = new Scans(loaded, (dimension, x, z, visitor) -> {
        now += cost;
        List<Thing> things = world.get(dimension + x + "," + z);
        if (things == null) {
            return Found.UNLOADED;
        }
        for (Thing thing : things) {
            boolean go = thing.id() < 0
                    ? visitor.blockEntity(thing.id(), thing.type()) : visitor.entity(thing.id(), thing.type());
            if (!go) {
                break;
            }
        }
        return x >= 0 ? Found.TICKING : Found.LOADED;
    }, () -> now);

    private static MedicConfig config(Map<String, Object> diagnostics) {
        return ConfigParser.parse(Map.of("diagnostics", diagnostics)).config().orElseThrow();
    }

    private void chunk(String dimension, int x, int z) {
        loaded.loaded(dimension, x, z);
        world.put(dimension + x + "," + z, new ArrayList<>());
    }

    private void put(String dimension, int x, int z, String type, int count) {
        for (int i = 0; i < count; i++) {
            world.get(dimension + x + "," + z).add(new Thing(nextEntity++, type));
        }
    }

    private Scan start(Scope scope) {
        return scans.start(scope, config, scheduler, ended::add).orElseThrow();
    }

    private void tick() {
        scheduler.run(0);
    }

    @Test
    void countsEverythingAndRanksChunks() {
        chunk(OVERWORLD, 0, 0);
        chunk(OVERWORLD, -5, -7);
        chunk(NETHER, 3, -3);
        put(OVERWORLD, 0, 0, "minecraft:cow", 3);
        put(OVERWORLD, -5, -7, "minecraft:item", 40);
        put(OVERWORLD, -5, -7, "minecraft:cow", 2);
        put(NETHER, 3, -3, "somemod:robot", 5);
        world.get(NETHER + "3,-3").add(new Thing(-1, "somemod:machine"));

        Scan scan = start(Scope.ALL);
        assertEquals(State.WAITING, scan.state());
        tick();
        assertEquals(List.of(scan), ended);
        assertEquals(State.COMPLETE, scan.state());
        assertEquals(3, scan.read());
        assertEquals(50, scan.sum().entityTotal());
        assertEquals(8, scan.sum().tickingEntities());
        assertEquals(new Tally.Count("minecraft:item", 40), scan.sum().entities().get(0));
        assertEquals(List.of(new Tally.Count("minecraft", 45), new Tally.Count("somemod", 6)),
                scan.sum().namespaces());
        assertEquals(new Spot(OVERWORLD, -5, -7, false, 42, "minecraft:item", 40), scan.entitySpots().get(0));
        assertEquals(new Spot(NETHER, 3, -3, true, 1, "somemod:machine", 1), scan.blockSpots().get(0));
        assertEquals(5, scan.dimensions().get(NETHER).entityTotal());
    }

    @Test
    void scopeLimitsWhatIsRead() {
        chunk(OVERWORLD, 0, 0);
        chunk(OVERWORLD, 1, 0);
        chunk(NETHER, 0, 0);
        assertEquals(1, start(Scope.dimension(NETHER)).total());
        tick();
        assertEquals(1, start(Scope.chunk(OVERWORLD, 1, 0)).total());
        tick();
        assertEquals(0, start(Scope.dimension("other:place")).total());
        tick();
        assertTrue(ended.stream().allMatch(scan -> scan.state() == State.COMPLETE));
    }

    @Test
    void entityThatMovesIsCountedOnce() {
        chunk(OVERWORLD, 0, 0);
        chunk(OVERWORLD, 1, 0);
        for (int x = 0; x < 2; x++) {
            world.get(OVERWORLD + x + ",0").add(new Thing(77, "minecraft:cow"));
        }
        Scan scan = start(Scope.ALL);
        tick();
        assertEquals(1, scan.sum().entityTotal());
    }

    @Test
    void unloadedChunksMakeItPartial() {
        chunk(OVERWORLD, 0, 0);
        chunk(OVERWORLD, 1, 0);
        Scan scan = start(Scope.ALL);
        world.remove(OVERWORLD + "1,0");
        tick();
        assertEquals(State.PARTIAL, scan.state());
        assertEquals(1, scan.read());
        assertEquals(1, scan.unloaded());
    }

    @Test
    void workIsSpreadOverTicksAndStopsAtTheTimeLimit() {
        for (int x = 0; x < 1000; x++) {
            chunk(OVERWORLD, x, 0);
        }
        cost = 100;
        Scan scan = start(Scope.ALL);
        tick();
        assertEquals(State.RUNNING, scan.state());
        assertEquals(10, scan.read());
        now += 31_000_000_000L;
        tick();
        assertEquals(State.PARTIAL, scan.state());
        assertTrue(scan.reason().contains("time limit"));
        assertEquals(10, scan.read());
    }

    @Test
    void onlyOneRunsAtATimeAndItCanBeCancelled() {
        for (int x = 0; x < 100; x++) {
            chunk(OVERWORLD, x, 0);
        }
        cost = 100;
        Scan scan = start(Scope.ALL);
        tick();
        assertTrue(scans.start(Scope.ALL, config, scheduler, ended::add).isEmpty());
        assertTrue(scans.cancel(scan, scheduler));
        assertFalse(scans.cancel(scan, scheduler));
        assertEquals(State.CANCELLED, scan.state());
        assertEquals("it was cancelled", scan.reason());
        assertEquals(1, ended.size());
        int read = scan.read();
        tick();
        assertEquals(read, scan.read());
        assertEquals(2, start(Scope.ALL).id());
    }

    @Test
    void closingTheSchedulerEndsTheScan() {
        chunk(OVERWORLD, 0, 0);
        Scan scan = start(Scope.ALL);
        scheduler.close();
        assertEquals(State.CANCELLED, scan.state());
        assertTrue(scans.running().isEmpty());
        assertTrue(scans.start(Scope.ALL, config, scheduler, ended::add).isEmpty());
        assertEquals(1, scans.latest().orElseThrow().id());
    }

    @Test
    void crowdedChunkTakesSeveralSteps() {
        chunk(OVERWORLD, 0, 0);
        chunk(OVERWORLD, 1, 0);
        put(OVERWORLD, 0, 0, "minecraft:item", 4200);
        put(OVERWORLD, 1, 0, "minecraft:cow", 7);
        for (int i = 1; i <= 1300; i++) {
            world.get(OVERWORLD + "0,0").add(new Thing(-i, "minecraft:chest"));
        }
        cost = 600;
        Scan scan = start(Scope.ALL);
        int ticks = 0;
        while (!scan.state().ended()) {
            tick();
            ticks++;
        }
        assertTrue(ticks >= 6, "took " + ticks);
        assertEquals(State.COMPLETE, scan.state());
        assertEquals(4207, scan.sum().entityTotal());
        assertEquals(1300, scan.sum().blockEntityTotal());
        assertEquals(4200, scan.entitySpots().get(0).count());
        assertEquals(2, scan.read());
    }

    @Test
    void chunkUnloadedHalfwayIsNotCounted() {
        chunk(OVERWORLD, 0, 0);
        put(OVERWORLD, 0, 0, "minecraft:item", 1200);
        cost = 1000;
        Scan scan = start(Scope.ALL);
        tick();
        world.clear();
        tick();
        tick();
        assertEquals(State.PARTIAL, scan.state());
        assertEquals(0, scan.sum().entityTotal());
        assertEquals(1, scan.unloaded());
    }

    @Test
    void waitsWhileTheServerIsOverloadedAndGivesUpInTime() {
        for (int x = 0; x < 100; x++) {
            chunk(OVERWORLD, x, 0);
        }
        cost = 100;
        Scan scan = start(Scope.ALL);
        scheduler.update(5e6);
        assertEquals(WorkScheduler.Mode.PAUSED, scheduler.mode());
        tick();
        assertEquals(0, scan.read());
        now += 31_000_000_000L;
        tick();
        assertEquals(State.PARTIAL, scan.state());
        assertTrue(scan.reason().contains("too busy"));
        assertTrue(scans.running().isEmpty());
        assertEquals(1, ended.size());
    }

    @Test
    void listsStayWithinTheirLimits() {
        config = config(Map.of("top_results", 3, "maximum_candidates", 10));
        for (int x = 0; x < 50; x++) {
            chunk(OVERWORLD, x, 0);
            put(OVERWORLD, x, 0, "minecraft:cow", x);
        }
        Scan scan = start(Scope.ALL);
        tick();
        assertEquals(List.of(49, 48, 47), scan.entitySpots().stream().map(Spot::count).toList());

        for (int x = 0; x < 50; x++) {
            put(OVERWORLD, x, 0, "mod:type" + x, 1);
        }
        scan = start(Scope.ALL);
        tick();
        assertEquals(State.PARTIAL, scan.state());
        assertTrue(scan.reason().contains("maximum_candidates"));
    }

    @Test
    void latestResultIsFoundPerDimension() {
        chunk(OVERWORLD, 0, 0);
        chunk(NETHER, 0, 0);
        assertTrue(scans.latestCovering(null).isEmpty());
        Scan all = start(Scope.ALL);
        assertTrue(scans.latestCovering(null).isEmpty());
        tick();
        Scan nether = start(Scope.dimension(NETHER));
        tick();
        start(Scope.chunk(OVERWORLD, 0, 0));
        tick();
        assertEquals(all, scans.latestCovering(null).orElseThrow());
        assertEquals(all, scans.latestCovering(OVERWORLD).orElseThrow());
        assertEquals(nether, scans.latestCovering(NETHER).orElseThrow());
        for (int i = 0; i < 5; i++) {
            start(Scope.chunk(OVERWORLD, 0, 0));
            tick();
        }
        assertTrue(scans.find(1).isEmpty());
        assertTrue(scans.find(8).isPresent());
    }

    @Test
    void loadedChunksFollowTheEvents() {
        for (int[] at : new int[][] {{0, 0}, {-1, 0}, {0, -1}, {-1_875_000, 1_875_000}}) {
            loaded.loaded(OVERWORLD, at[0], at[1]);
            assertTrue(loaded.contains(OVERWORLD, at[0], at[1]));
            long key = LoadedChunks.key(at[0], at[1]);
            assertEquals(at[0], LoadedChunks.x(key));
            assertEquals(at[1], LoadedChunks.z(key));
        }
        assertEquals(4, loaded.of(OVERWORLD).length);
        loaded.unloaded(OVERWORLD, -1, 0);
        loaded.unloaded(OVERWORLD, 9, 9);
        loaded.unloaded("other:place", 0, 0);
        assertFalse(loaded.contains(OVERWORLD, -1, 0));
        assertEquals(3, loaded.of(OVERWORLD).length);
        loaded.dimensionUnloaded(OVERWORLD);
        assertEquals(0, loaded.of(OVERWORLD).length);
    }
}
