package com.gogleox.servermedic.diagnostic;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ForcedChunksSavedData;
import net.minecraftforge.common.world.ForgeChunkManager.TicketTracker;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Chunks that are registered to stay loaded. Forge doesn't say which mod a registration belongs to, and
 * other kinds of chunk loading aren't registered anywhere that can be read.
 */
public record HeldChunks(List<ChunkPos> byCommand, List<ChunkPos> byBlocks, List<ChunkPos> byEntities) {

    public static HeldChunks of(ServerLevel level) {
        // The game reads this at startup, so asking for it here doesn't touch the disk.
        ForcedChunksSavedData data = level.getDataStorage().get(ForcedChunksSavedData::load, ForcedChunksSavedData.FILE_ID);
        return new HeldChunks(positions(level.getForcedChunks()),
                data == null ? List.of() : positions(all(data.getBlockForcedChunks())),
                data == null ? List.of() : positions(all(data.getEntityForcedChunks())));
    }

    public int total() {
        return byCommand.size() + byBlocks.size() + byEntities.size();
    }

    private static LongSet all(TicketTracker<?> tracker) {
        LongSet all = new LongOpenHashSet();
        for (Collection<LongSet> sets : List.of(tracker.getChunks().values(), tracker.getTickingChunks().values())) {
            sets.forEach(all::addAll);
        }
        return all;
    }

    private static List<ChunkPos> positions(LongSet chunks) {
        List<ChunkPos> positions = new ArrayList<>(chunks.size());
        chunks.forEach((long chunk) -> positions.add(new ChunkPos(chunk)));
        positions.sort((a, b) -> a.x != b.x ? Integer.compare(a.x, b.x) : Integer.compare(a.z, b.z));
        return positions;
    }
}
