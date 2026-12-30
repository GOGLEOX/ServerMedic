package com.gogleox.servermedic.monitor;

import java.util.List;
import java.util.OptionalInt;

/** Loaded content per dimension at one moment, taken from counters the game already keeps. */
public record WorldReading(int players, List<Dimension> dimensions) {

    public WorldReading {
        dimensions = List.copyOf(dimensions);
    }

    /**
     * @param chunks       chunks the server is holding, including the partly loaded edge around players
     * @param entities     empty if the game's counter could not be read
     * @param forcedChunks chunks kept loaded by the vanilla {@code /forceload} command
     */
    public record Dimension(String id, int chunks, OptionalInt entities, int forcedChunks) {
    }

    public int chunks() {
        return dimensions.stream().mapToInt(Dimension::chunks).sum();
    }

    /** Empty if any dimension's count is missing, so a partial total never looks complete. */
    public OptionalInt entities() {
        if (dimensions.stream().anyMatch(d -> d.entities().isEmpty())) {
            return OptionalInt.empty();
        }
        return OptionalInt.of(dimensions.stream().mapToInt(d -> d.entities().getAsInt()).sum());
    }
}
