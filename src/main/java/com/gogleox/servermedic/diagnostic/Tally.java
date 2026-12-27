package com.gogleox.servermedic.diagnostic;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Counts for one dimension, or for several added together. */
public final class Tally {
    /** A name and how often it was seen. */
    public record Count(String name, long count) {
    }

    private final Map<String, Long> entities = new TreeMap<>();
    private final Map<String, Long> blockEntities = new TreeMap<>();
    private int chunks;
    private int tickingChunks;
    private long tickingEntities;

    void add(boolean ticking, Map<String, Integer> chunkEntities, Map<String, Integer> chunkBlockEntities) {
        chunks++;
        tickingChunks += ticking ? 1 : 0;
        chunkEntities.forEach((type, count) -> {
            entities.merge(type, (long) count, Long::sum);
            tickingEntities += ticking ? count : 0;
        });
        chunkBlockEntities.forEach((type, count) -> blockEntities.merge(type, (long) count, Long::sum));
    }

    void add(Tally other) {
        other.entities.forEach((type, count) -> entities.merge(type, count, Long::sum));
        other.blockEntities.forEach((type, count) -> blockEntities.merge(type, count, Long::sum));
        chunks += other.chunks;
        tickingChunks += other.tickingChunks;
        tickingEntities += other.tickingEntities;
    }

    int types() {
        return entities.size() + blockEntities.size();
    }

    public int chunks() {
        return chunks;
    }

    public int tickingChunks() {
        return tickingChunks;
    }

    public long entityTotal() {
        return total(entities);
    }

    /** Entities in chunks where they are active. */
    public long tickingEntities() {
        return tickingEntities;
    }

    public long blockEntityTotal() {
        return total(blockEntities);
    }

    private static long total(Map<String, Long> counts) {
        return counts.values().stream().mapToLong(Long::longValue).sum();
    }

    /** Most common first. */
    public List<Count> entities() {
        return sorted(entities);
    }

    public List<Count> blockEntities() {
        return sorted(blockEntities);
    }

    /** Entities and block entities by the part of their ID before the colon, which is usually the mod. */
    public List<Count> namespaces() {
        Map<String, Long> namespaces = new TreeMap<>();
        for (Map<String, Long> counts : List.of(entities, blockEntities)) {
            counts.forEach((type, count) ->
                    namespaces.merge(type.substring(0, type.indexOf(':')), count, Long::sum));
        }
        return sorted(namespaces);
    }

    private static List<Count> sorted(Map<String, Long> counts) {
        return counts.entrySet().stream()
                .map(entry -> new Count(entry.getKey(), entry.getValue()))
                .sorted(Comparator.comparingLong(Count::count).reversed().thenComparing(Count::name))
                .toList();
    }
}
