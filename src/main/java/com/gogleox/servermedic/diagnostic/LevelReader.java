package com.gogleox.servermedic.diagnostic;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;

import java.util.IdentityHashMap;
import java.util.Map;

/** Reads chunks through calls that return nothing for an unloaded chunk instead of loading it. */
public final class LevelReader implements WorldReader {
    private static final EntityTypeTest<Entity, Entity> EVERYTHING = EntityTypeTest.forClass(Entity.class);

    private final MinecraftServer server;
    private final Map<Object, String> names = new IdentityHashMap<>();

    public LevelReader(MinecraftServer server) {
        this.server = server;
    }

    @Override
    public Found visit(String dimension, int x, int z, Visitor visitor) {
        ResourceLocation id = ResourceLocation.tryParse(dimension);
        ServerLevel level = id == null ? null : server.getLevel(ResourceKey.create(Registries.DIMENSION, id));
        LevelChunk chunk = level == null ? null : level.getChunkSource().getChunkNow(x, z);
        if (chunk == null) {
            return Found.UNLOADED;
        }
        Found found = level.isPositionEntityTicking(chunk.getPos().getWorldPosition()) ? Found.TICKING : Found.LOADED;
        for (BlockEntity blockEntity : chunk.getBlockEntities().values()) {
            if (!visitor.blockEntity(blockEntity.getBlockPos().asLong(), name(blockEntity.getType()))) {
                return found;
            }
        }
        ChunkPos position = chunk.getPos();
        AABB column = new AABB(position.getMinBlockX(), level.getMinBuildHeight() - 4096, position.getMinBlockZ(),
                position.getMaxBlockX() + 1, level.getMaxBuildHeight() + 4096, position.getMaxBlockZ() + 1);
        // The box also finds neighbors that reach into it, so each entity is matched to its own chunk.
        level.getEntities().get(EVERYTHING, column, entity ->
                !entity.chunkPosition().equals(position) || visitor.entity(entity.getId(), name(entity.getType()))
                        ? AbortableIterationConsumer.Continuation.CONTINUE
                        : AbortableIterationConsumer.Continuation.ABORT);
        return found;
    }

    private String name(EntityType<?> type) {
        return names.computeIfAbsent(type, key -> EntityType.getKey(type).toString());
    }

    private String name(BlockEntityType<?> type) {
        return names.computeIfAbsent(type, key -> {
            ResourceLocation id = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(type);
            return id == null ? "unknown:unregistered" : id.toString();
        });
    }
}
