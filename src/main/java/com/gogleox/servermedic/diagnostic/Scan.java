package com.gogleox.servermedic.diagnostic;

import com.gogleox.servermedic.budget.Job;
import com.gogleox.servermedic.diagnostic.WorldReader.Found;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Counts what is in the chunks that were loaded when it started, in small steps. A crowded chunk takes several.
 * It keeps no hold on the world between steps. The world goes on meanwhile, so the counts aren't from a single moment.
 */
public final class Scan implements Job {
    /** The most entities it tells apart, to not count one twice that moves to another chunk. */
    private static final int MAX_ENTITIES = 200_000;
    /** The most things to count in one step. */
    private static final int STEP_SIZE = 500;

    public enum State {
        WAITING,
        RUNNING,
        COMPLETE,
        /** Ended early or missed something, see {@link #reason()}. */
        PARTIAL,
        CANCELLED;

        public boolean ended() {
            return compareTo(COMPLETE) >= 0;
        }
    }

    /** @param chunk true if only one chunk was asked for */
    public record Scope(String dimension, boolean chunk, int x, int z) {
        /** Every dimension. */
        public static final Scope ALL = new Scope(null, false, 0, 0);

        public static Scope dimension(String id) {
            return new Scope(id, false, 0, 0);
        }

        public static Scope chunk(String dimension, int x, int z) {
            return new Scope(dimension, true, x, z);
        }
    }

    /**
     * @param maxTypes the most different types it keeps apart
     * @param top      how many of the fullest chunks it remembers
     */
    record Limits(Duration time, int maxTypes, int top) {
    }

    private record Part(String dimension, long[] chunks) {
    }

    private final int id;
    private final Scope scope;
    private final Instant startedWall;
    private final long startedAt;
    private final Limits limits;
    private final WorldReader reader;
    private final LongSupplier clock;
    private final Consumer<Scan> onEnd;

    private final List<Part> parts = new ArrayList<>();
    private final int total;
    private int part;
    private int next;
    private int unloaded;

    private State state = State.WAITING;
    private String reason;
    private long endedAt;

    private final Map<String, Tally> dimensions = new TreeMap<>();
    private final PriorityQueue<Spot> entitySpots = new PriorityQueue<>(Comparator.comparingInt(Spot::count));
    private final PriorityQueue<Spot> blockSpots = new PriorityQueue<>(Comparator.comparingInt(Spot::count));
    private IntOpenHashSet seen = new IntOpenHashSet();
    private int types;

    private final Map<String, Integer> chunkEntities = new HashMap<>();
    private final Map<String, Integer> chunkBlocks = new HashMap<>();
    private final LongOpenHashSet chunkPositions = new LongOpenHashSet();
    private int counted;
    private boolean moreInChunk;
    /** Skips what earlier steps counted and stops the reader when this step has done its share. */
    private final WorldReader.Visitor visitor = new WorldReader.Visitor() {
        @Override
        public boolean entity(int entity, String type) {
            return seen.contains(entity) || roomLeft() && seen.add(entity) && count(chunkEntities, type);
        }

        @Override
        public boolean blockEntity(long position, String type) {
            return chunkPositions.contains(position)
                    || roomLeft() && chunkPositions.add(position) && count(chunkBlocks, type);
        }

        private boolean roomLeft() {
            moreInChunk = counted >= STEP_SIZE;
            return !moreInChunk;
        }

        private boolean count(Map<String, Integer> counts, String type) {
            counts.merge(type, 1, Integer::sum);
            counted++;
            return true;
        }
    };

    Scan(int id, Scope scope, LoadedChunks loaded, WorldReader reader, Limits limits, Instant startedWall,
         LongSupplier clock, Consumer<Scan> onEnd) {
        this.id = id;
        this.scope = scope;
        this.reader = reader;
        this.limits = limits;
        this.startedWall = startedWall;
        this.clock = clock;
        this.startedAt = clock.getAsLong();
        this.onEnd = onEnd;
        if (scope.chunk()) {
            parts.add(new Part(scope.dimension(), new long[] {LoadedChunks.key(scope.x(), scope.z())}));
        } else {
            for (String dimension : loaded.dimensions()) {
                if (scope.dimension() == null || scope.dimension().equals(dimension)) {
                    parts.add(new Part(dimension, loaded.of(dimension)));
                }
            }
        }
        this.total = parts.stream().mapToInt(p -> p.chunks().length).sum();
    }

    @Override
    public boolean step() {
        state = State.RUNNING;
        if (outOfTime()) {
            return end(State.PARTIAL, "the time limit was reached");
        }
        while (part < parts.size() && next >= parts.get(part).chunks().length) {
            part++;
            next = 0;
        }
        if (part >= parts.size()) {
            return unloaded == 0
                    ? end(State.COMPLETE, null)
                    : end(State.PARTIAL, unloaded + (unloaded == 1 ? " chunk was" : " chunks were")
                            + " unloaded before the scan got there");
        }
        Part current = parts.get(part);
        long chunk = current.chunks()[next];
        read(current.dimension(), LoadedChunks.x(chunk), LoadedChunks.z(chunk));
        if (types > limits.maxTypes()) {
            return end(State.PARTIAL, "there are more types than diagnostics.maximum_candidates");
        }
        if (seen.size() > MAX_ENTITIES) {
            return end(State.PARTIAL, "there are more than " + MAX_ENTITIES + " entities");
        }
        return false;
    }

    private void read(String dimension, int x, int z) {
        counted = 0;
        moreInChunk = false;
        Found found = reader.visit(dimension, x, z, visitor);
        if (found != Found.UNLOADED && moreInChunk && seen.size() <= MAX_ENTITIES) {
            return;
        }
        next++;
        if (found == Found.UNLOADED) {
            unloaded++;
        } else {
            keep(dimension, x, z, found);
        }
        chunkEntities.clear();
        chunkBlocks.clear();
        chunkPositions.clear();
    }

    private void keep(String dimension, int x, int z, Found found) {
        boolean ticking = found == Found.TICKING;
        Tally tally = dimensions.computeIfAbsent(dimension, name -> new Tally());
        int before = tally.types();
        tally.add(ticking, chunkEntities, chunkBlocks);
        types += tally.types() - before;
        remember(entitySpots, dimension, x, z, ticking, chunkEntities);
        remember(blockSpots, dimension, x, z, ticking, chunkBlocks);
    }

    private void remember(PriorityQueue<Spot> spots, String dimension, int x, int z, boolean ticking,
                          Map<String, Integer> counts) {
        int count = 0;
        String mostly = null;
        int most = 0;
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            count += entry.getValue();
            if (entry.getValue() > most) {
                most = entry.getValue();
                mostly = entry.getKey();
            }
        }
        if (count == 0 || spots.size() >= limits.top() && spots.peek().count() >= count) {
            return;
        }
        spots.add(new Spot(dimension, x, z, ticking, count, mostly, most));
        if (spots.size() > limits.top()) {
            spots.poll();
        }
    }

    private boolean outOfTime() {
        return clock.getAsLong() - startedAt > limits.time().toNanos();
    }

    @Override
    public boolean passedOver() {
        return outOfTime() && end(State.PARTIAL, "the server was too busy to finish it in time");
    }

    @Override
    public void abandoned() {
        if (!state.ended()) {
            end(State.CANCELLED, reason == null ? "it was stopped by a reload, an error or the server" : reason);
        }
    }

    /** Sets the reason that is given if the scan is abandoned next. */
    void cancelledBy(String who) {
        reason = who;
    }

    private boolean end(State outcome, String why) {
        state = outcome;
        reason = why;
        endedAt = clock.getAsLong();
        seen = new IntOpenHashSet(0);
        parts.clear();
        onEnd.accept(this);
        return true;
    }

    public int id() {
        return id;
    }

    public Scope scope() {
        return scope;
    }

    public State state() {
        return state;
    }

    /** Why the result isn't complete, or null. */
    public String reason() {
        return reason;
    }

    public Instant startedWall() {
        return startedWall;
    }

    public Duration taken() {
        return Duration.ofNanos((state.ended() ? endedAt : clock.getAsLong()) - startedAt);
    }

    /** Chunks that were loaded at the start. */
    public int total() {
        return total;
    }

    public int unloaded() {
        return unloaded;
    }

    public int read() {
        return dimensions.values().stream().mapToInt(Tally::chunks).sum();
    }

    public Map<String, Tally> dimensions() {
        return Collections.unmodifiableMap(dimensions);
    }

    /** All dimensions added together. */
    public Tally sum() {
        Tally sum = new Tally();
        dimensions.values().forEach(sum::add);
        return sum;
    }

    /** The chunks with the most entities, fullest first. */
    public List<Spot> entitySpots() {
        return sorted(entitySpots);
    }

    public List<Spot> blockSpots() {
        return sorted(blockSpots);
    }

    private static List<Spot> sorted(PriorityQueue<Spot> spots) {
        return spots.stream().sorted(Comparator.comparingInt(Spot::count).reversed()
                .thenComparing(Spot::dimension).thenComparingInt(Spot::x).thenComparingInt(Spot::z)).toList();
    }
}
