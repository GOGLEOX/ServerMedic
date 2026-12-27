package com.gogleox.servermedic.diagnostic;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

import java.util.Optional;

/** Finds a place to stand inside a loaded chunk, reading nothing outside of it. */
public final class SafeSpot {
    /** Columns to try, from the middle outwards. */
    private static final int[] COLUMNS = {8, 5, 11, 2, 14};

    private SafeSpot() {
    }

    /** @return empty if the chunk isn't loaded or has no safe place */
    public static Optional<Vec3> find(ServerLevel level, int chunkX, int chunkZ, ServerPlayer player) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(chunkX, chunkZ);
        if (chunk == null) {
            return Optional.empty();
        }
        int ceiling = Math.min(level.getMaxBuildHeight(), level.getMinBuildHeight() + level.getLogicalHeight());
        for (int x : COLUMNS) {
            for (int z : COLUMNS) {
                BlockPos.MutableBlockPos feet = new BlockPos.MutableBlockPos(
                        chunk.getPos().getBlockX(x), 0, chunk.getPos().getBlockZ(z));
                if (!level.getWorldBorder().isWithinBounds(feet)) {
                    continue;
                }
                // Below the ceiling, or a player in the Nether would end up on top of the roof.
                int top = Math.min(ceiling - 2, chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z) + 1);
                for (int y = top; y > level.getMinBuildHeight(); y--) {
                    feet.setY(y);
                    if (canStand(chunk, feet)) {
                        Vec3 place = Vec3.atBottomCenterOf(feet);
                        if (level.noCollision(player, player.getDimensions(player.getPose()).makeBoundingBox(place))) {
                            return Optional.of(place);
                        }
                    }
                }
            }
        }
        return Optional.empty();
    }

    private static boolean canStand(LevelChunk chunk, BlockPos feet) {
        BlockPos below = feet.below();
        BlockState floor = chunk.getBlockState(below);
        return floor.isFaceSturdy(chunk, below, Direction.UP)
                && !floor.is(Blocks.MAGMA_BLOCK) && !floor.is(BlockTags.CAMPFIRES)
                && isFree(chunk, feet) && isFree(chunk, feet.above());
    }

    /** Only real air counts, which rules out fluids, fire, portals, webs and anything a mod adds. */
    private static boolean isFree(LevelChunk chunk, BlockPos position) {
        return chunk.getBlockState(position).isAir();
    }
}
