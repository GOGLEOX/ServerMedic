package com.gogleox.servermedic.remediation;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/** A world in memory. It only holds the overworld. */
final class FakeRealm implements Realm {
    static final String WORLD = "minecraft:overworld";
    static final int OLD = 10_000;

    final Map<UUID, Facts> entities = new LinkedHashMap<>();
    final Set<Long> loaded = new HashSet<>();
    final Set<Long> forced = new HashSet<>();
    final List<UUID> removed = new ArrayList<>();
    /** Runs just before an entity is removed, like a mod that reacts to it. */
    Consumer<UUID> onRemove = id -> { };
    final Map<String, Integer> calls = new HashMap<>();
    String saveProblem;
    int saves;
    private long next = 1;

    static long key(int x, int z) {
        return (long) x << 32 | z & 0xFFFFFFFFL;
    }

    static Facts item(double x, double z) {
        return new Facts(Category.ITEMS, "minecraft:item", "minecraft:dirt", "minecraft:dirt*1", x, 64, z, OLD,
                Double.POSITIVE_INFINITY, Set.of());
    }

    static Facts mob(String type, Protection... seen) {
        Set<Protection> reasons = EnumSet.noneOf(Protection.class);
        reasons.addAll(List.of(seen));
        return new Facts(Category.MOBS, type, null, "", 1, 64, 1, Facts.UNKNOWN_AGE, Double.POSITIVE_INFINITY, reasons);
    }

    UUID add(Facts facts) {
        UUID id = new UUID(0, next++);
        entities.put(id, facts);
        loaded.add(key(chunk(facts.x()), chunk(facts.z())));
        return id;
    }

    private static int chunk(double block) {
        return (int) Math.floor(block / 16);
    }

    @Override
    public boolean isLoaded(String dimension, int chunkX, int chunkZ) {
        return dimension.equals(WORLD) && loaded.contains(key(chunkX, chunkZ));
    }

    @Override
    public List<int[]> loadedChunks(String dimension) {
        return !dimension.equals(WORLD) ? List.of()
                : loaded.stream().map(key -> new int[] {(int) (key >> 32), (int) (long) key}).toList();
    }

    @Override
    public List<UUID> list(String dimension, int chunkX, int chunkZ, Category category, int limit) {
        if (!isLoaded(dimension, chunkX, chunkZ)) {
            return null;
        }
        return entities.entrySet().stream()
                .filter(entry -> chunk(entry.getValue().x()) == chunkX && chunk(entry.getValue().z()) == chunkZ)
                .filter(entry -> category == Category.ENTITIES || entry.getValue().category() == category)
                .limit(limit).map(Map.Entry::getKey).toList();
    }

    @Override
    public Facts look(String dimension, UUID id, List<String> protectedTags) {
        calls.merge("look", 1, Integer::sum);
        Facts facts = entities.get(id);
        return facts == null || !isLoaded(dimension, chunk(facts.x()), chunk(facts.z())) ? null : facts;
    }

    @Override
    public boolean remove(String dimension, UUID id) {
        onRemove.accept(id);
        removed.add(id);
        return entities.remove(id) != null;
    }

    @Override
    public boolean isForced(String dimension, int chunkX, int chunkZ) {
        return dimension.equals(WORLD) && forced.contains(key(chunkX, chunkZ));
    }

    @Override
    public boolean release(String dimension, int chunkX, int chunkZ) {
        return forced.remove(key(chunkX, chunkZ));
    }

    @Override
    public String saveProblem() {
        return saveProblem;
    }

    @Override
    public boolean save() {
        saves++;
        return true;
    }
}
