package com.gogleox.servermedic.diagnostic;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The fully loaded chunks of each dimension, kept up to date from the game's load and unload events.
 * The game has no public list of them. Used on the server thread only.
 */
public final class LoadedChunks {
    private static final long[] NONE = {};

    private final Map<String, LongOpenHashSet> dimensions = new TreeMap<>();

    public void loaded(String dimension, int x, int z) {
        dimensions.computeIfAbsent(dimension, name -> new LongOpenHashSet()).add(key(x, z));
    }

    public void unloaded(String dimension, int x, int z) {
        LongOpenHashSet chunks = dimensions.get(dimension);
        if (chunks != null && chunks.remove(key(x, z)) && chunks.isEmpty()) {
            dimensions.remove(dimension);
        }
    }

    public void dimensionUnloaded(String dimension) {
        dimensions.remove(dimension);
    }

    public void clear() {
        dimensions.clear();
    }

    public boolean contains(String dimension, int x, int z) {
        LongOpenHashSet chunks = dimensions.get(dimension);
        return chunks != null && chunks.contains(key(x, z));
    }

    Iterable<String> dimensions() {
        return List.copyOf(dimensions.keySet());
    }

    /** A copy, in no particular order. */
    public long[] of(String dimension) {
        LongOpenHashSet chunks = dimensions.get(dimension);
        return chunks == null ? NONE : chunks.toLongArray();
    }

    static long key(int x, int z) {
        return x & 0xFFFFFFFFL | (long) z << 32;
    }

    public static int x(long key) {
        return (int) key;
    }

    public static int z(long key) {
        return (int) (key >> 32);
    }
}
