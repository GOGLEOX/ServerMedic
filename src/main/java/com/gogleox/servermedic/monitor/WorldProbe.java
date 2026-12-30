package com.gogleox.servermedic.monitor;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** Reads the game's own running totals. It never walks through chunks or entities, or loads any. */
public final class WorldProbe implements Supplier<WorldReading> {
    private final MinecraftServer server;

    public WorldProbe(MinecraftServer server) {
        this.server = server;
    }

    @Override
    public WorldReading get() {
        List<WorldReading.Dimension> dimensions = new ArrayList<>();
        for (ServerLevel level : server.getAllLevels()) {
            dimensions.add(new WorldReading.Dimension(
                    level.dimension().location().toString(),
                    level.getChunkSource().getLoadedChunksCount(),
                    EntityTotals.parse(level.gatherChunkSourceStats()),
                    level.getForcedChunks().size()));
        }
        return new WorldReading(server.getPlayerCount(), dimensions);
    }
}
