package com.gogleox.servermedic.remediation;

import com.gogleox.servermedic.diagnostic.LoadedChunks;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.decoration.HangingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.entity.vehicle.ContainerEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/** Reads and changes the real world. Entities are looked up anew every time and never kept. */
public final class LevelRealm implements Realm {
    private static final EntityTypeTest<Entity, Entity> EVERYTHING = EntityTypeTest.forClass(Entity.class);
    /** Set on items that a player dropped or left behind on death, where the game itself doesn't note it. */
    private static final String PLAYER_DROP = "servermedic:player_drop";
    private static final int NEVER_PICKED_UP = 32767;
    private static final double MOVING = 0.01;

    private final MinecraftServer server;
    private final LoadedChunks loaded;

    public LevelRealm(MinecraftServer server, LoadedChunks loaded) {
        this.server = server;
        this.loaded = loaded;
    }

    /** Marks an item so that a cleanup leaves it alone. */
    public static void markPlayerDrop(ItemEntity item) {
        item.getPersistentData().putBoolean(PLAYER_DROP, true);
    }

    @Override
    public boolean isLoaded(String dimension, int chunkX, int chunkZ) {
        return loaded.contains(dimension, chunkX, chunkZ);
    }

    @Override
    public List<int[]> loadedChunks(String dimension) {
        List<int[]> chunks = new ArrayList<>();
        for (long chunk : loaded.of(dimension)) {
            chunks.add(new int[] {LoadedChunks.x(chunk), LoadedChunks.z(chunk)});
        }
        return chunks;
    }

    private ServerLevel level(String dimension) {
        ResourceLocation id = ResourceLocation.tryParse(dimension);
        return id == null ? null : server.getLevel(ResourceKey.create(Registries.DIMENSION, id));
    }

    @Override
    public List<UUID> list(String dimension, int chunkX, int chunkZ, Category category, int limit) {
        ServerLevel level = level(dimension);
        LevelChunk chunk = level == null ? null : level.getChunkSource().getChunkNow(chunkX, chunkZ);
        if (chunk == null) {
            return null;
        }
        ChunkPos position = chunk.getPos();
        AABB column = new AABB(position.getMinBlockX(), level.getMinBuildHeight() - 4096, position.getMinBlockZ(),
                position.getMaxBlockX() + 1, level.getMaxBuildHeight() + 4096, position.getMaxBlockZ() + 1);
        List<UUID> found = new ArrayList<>();
        level.getEntities().get(EVERYTHING, column, entity -> {
            if (entity.chunkPosition().equals(position)
                    && (category == Category.ENTITIES || category(entity) == category)) {
                found.add(entity.getUUID());
            }
            return found.size() < limit
                    ? AbortableIterationConsumer.Continuation.CONTINUE : AbortableIterationConsumer.Continuation.ABORT;
        });
        return found;
    }

    private static Category category(Entity entity) {
        return entity instanceof ItemEntity ? Category.ITEMS
                : entity instanceof ExperienceOrb ? Category.XP
                : entity instanceof Projectile ? Category.PROJECTILES
                : entity instanceof Mob ? Category.MOBS
                : entity instanceof Boat || entity instanceof AbstractMinecart ? Category.VEHICLES
                : Category.ENTITIES;
    }

    /** The entity, if it is alive and its chunk is fully loaded. */
    private Entity find(String dimension, UUID id) {
        ServerLevel level = level(dimension);
        Entity entity = level == null ? null : level.getEntity(id);
        if (entity == null || entity.isRemoved() || !entity.isAlive()) {
            return null;
        }
        ChunkPos chunk = entity.chunkPosition();
        return level.getChunkSource().getChunkNow(chunk.x, chunk.z) == null ? null : entity;
    }

    @Override
    public Facts look(String dimension, UUID id, List<String> protectedTags) {
        Entity entity = find(dimension, id);
        if (entity == null) {
            return null;
        }
        Set<Protection> seen = EnumSet.noneOf(Protection.class);
        String type = EntityType.getKey(entity.getType()).toString();
        general(entity, type, seen);
        if (tagged(protectedTags, Registries.ENTITY_TYPE, tag -> entity.getType().is(tag))) {
            seen.add(Protection.CONFIGURED);
        }
        String item = null;
        String mark = "";
        int age = Facts.UNKNOWN_AGE;
        if (entity instanceof ItemEntity dropped) {
            ItemStack stack = dropped.getItem();
            ResourceLocation key = ForgeRegistries.ITEMS.getKey(stack.getItem());
            item = key == null ? "unknown:unregistered" : key.toString();
            mark = item + "*" + stack.getCount();
            age = Math.max(Facts.UNKNOWN_AGE, dropped.getAge());
            item(dropped, stack, key, seen);
            if (tagged(protectedTags, Registries.ITEM, stack::is)) {
                seen.add(Protection.CONFIGURED);
            }
        } else if (entity instanceof ExperienceOrb orb) {
            CompoundTag data = new CompoundTag();
            orb.addAdditionalSaveData(data);
            mark = orb.getValue() + "*" + data.getInt("Count");
            age = age(data, "Age");
        } else if (entity instanceof AbstractArrow arrow) {
            CompoundTag data = new CompoundTag();
            arrow.addAdditionalSaveData(data);
            age = age(data, "life");
            arrow(data, seen);
        } else if (entity instanceof Mob mob) {
            mob(mob, seen);
        } else if (entity instanceof AbstractMinecart cart && cart.hasCustomDisplay()) {
            seen.add(Protection.MARKED);
        }
        if ((entity instanceof Boat || entity instanceof AbstractMinecart)
                && entity.getDeltaMovement().horizontalDistanceSqr() > MOVING * MOVING) {
            seen.add(Protection.MOVING);
        }
        return new Facts(category(entity), type, item, mark, entity.getX(), entity.getY(), entity.getZ(), age,
                playerDistance(entity), seen);
    }

    private static int age(CompoundTag data, String key) {
        return data.contains(key, Tag.TAG_ANY_NUMERIC) ? Math.max(Facts.UNKNOWN_AGE, data.getInt(key))
                : Facts.UNKNOWN_AGE;
    }

    private static double playerDistance(Entity entity) {
        double nearest = Double.POSITIVE_INFINITY;
        for (Player player : entity.level().players()) {
            nearest = Math.min(nearest, player.distanceToSqr(entity));
        }
        return Math.sqrt(nearest);
    }

    private static <T> boolean tagged(List<String> tags, ResourceKey<Registry<T>> registry,
                                      Predicate<TagKey<T>> has) {
        for (String tag : tags) {
            ResourceLocation id = ResourceLocation.tryParse(tag);
            if (id != null && has.test(TagKey.create(registry, id))) {
                return true;
            }
        }
        return false;
    }

    private static void general(Entity entity, String type, Set<Protection> seen) {
        if (entity instanceof Player) {
            seen.add(Protection.PLAYER);
        }
        if (entity instanceof AbstractVillager) {
            seen.add(Protection.VILLAGER);
        }
        if (entity instanceof WitherBoss || entity instanceof EnderDragon) {
            seen.add(Protection.BOSS);
        }
        if (entity instanceof ArmorStand || entity instanceof HangingEntity || entity instanceof Display) {
            seen.add(Protection.DECORATION);
        }
        if (entity instanceof ContainerEntity) {
            seen.add(Protection.STORAGE);
        }
        if (entity.isPassenger() || entity.isVehicle()) {
            seen.add(Protection.RIDING);
        }
        if (entity instanceof OwnableEntity owned && (owned.getOwnerUUID() != null || !(owned instanceof TamableAnimal))) {
            seen.add(Protection.TAMED);
        }
        if (entity.hasCustomName()) {
            seen.add(Protection.NAMED);
        }
        // A mod's own class behind a game type may do anything when it is removed.
        if (!type.startsWith("minecraft:") || !entity.getClass().getName().startsWith("net.minecraft.")) {
            seen.add(Protection.MODDED);
        }
        CompoundTag extra = entity.getPersistentData();
        if (extra.getBoolean(PLAYER_DROP)) {
            seen.add(Protection.OWNED);
        } else if (!extra.isEmpty()) {
            seen.add(Protection.MARKED);
        }
        if (!entity.getTags().isEmpty() || entity.getTeam() != null || entity.isInvulnerable() || entity.isSilent()
                || entity.isNoGravity() || entity.hasGlowingTag()) {
            seen.add(Protection.MARKED);
        }
    }

    private static void item(ItemEntity dropped, ItemStack stack, ResourceLocation key, Set<Protection> seen) {
        if (key == null || !key.getNamespace().equals("minecraft")) {
            seen.add(Protection.MODDED);
        }
        if (stack.isEmpty() || stack.hasTag() || stack.getRarity() != Rarity.COMMON) {
            // Extra data can be large, so it isn't read any further.
            seen.add(Protection.SPECIAL);
            return;
        }
        CompoundTag data = new CompoundTag();
        dropped.addAdditionalSaveData(data);
        if (data.contains("Thrower") || data.contains("Owner")) {
            seen.add(Protection.OWNED);
        }
        if (data.getInt("PickupDelay") == NEVER_PICKED_UP) {
            seen.add(Protection.MARKED);
        }
        // Mods can attach data to a stack without giving it a tag.
        if (!Set.of("id", "Count").containsAll(data.getCompound("Item").getAllKeys())) {
            seen.add(Protection.SPECIAL);
        }
    }

    private static void arrow(CompoundTag data, Set<Protection> seen) {
        if (data.contains("Owner")) {
            seen.add(Protection.OWNED);
        }
        if (!data.getBoolean("inGround")) {
            seen.add(Protection.MOVING);
        }
        if (data.contains("Potion") || data.contains("Color") || data.contains("CustomPotionEffects")) {
            seen.add(Protection.SPECIAL);
        }
    }

    private static void mob(Mob mob, Set<Protection> seen) {
        // Until a chunk with a leashed mob starts ticking, only the saved data knows about the leash.
        CompoundTag data = new CompoundTag();
        mob.addAdditionalSaveData(data);
        if (mob.isLeashed() || data.contains("Leash")) {
            seen.add(Protection.LEASHED);
        }
        if (mob.isPersistenceRequired() || mob.requiresCustomPersistence() || !mob.removeWhenFarAway(Double.MAX_VALUE)) {
            seen.add(Protection.PERSISTENT);
        }
        for (ItemStack worn : mob.getAllSlots()) {
            if (!worn.isEmpty()) {
                seen.add(Protection.EQUIPPED);
            }
        }
        if (mob instanceof EnderMan enderman && enderman.getCarriedBlock() != null) {
            seen.add(Protection.EQUIPPED);
        }
        if (mob instanceof Creeper creeper && creeper.isPowered()) {
            seen.add(Protection.RARE);
        }
        if (mob.isNoAi()) {
            seen.add(Protection.MARKED);
        }
    }

    @Override
    public boolean remove(String dimension, UUID id) {
        Entity entity = find(dimension, id);
        if (entity == null) {
            return false;
        }
        // Like /kill without the kill: no death, no drops, no experience and no slimes splitting.
        entity.discard();
        return entity.isRemoved() && entity.level() instanceof ServerLevel level && level.getEntity(id) == null;
    }

    @Override
    public boolean isForced(String dimension, int chunkX, int chunkZ) {
        ServerLevel level = level(dimension);
        return level != null && level.getForcedChunks().contains(ChunkPos.asLong(chunkX, chunkZ));
    }

    @Override
    public boolean release(String dimension, int chunkX, int chunkZ) {
        ServerLevel level = level(dimension);
        return level != null && level.setChunkForced(chunkX, chunkZ, false);
    }

    @Override
    public String saveProblem() {
        for (ServerLevel level : server.getAllLevels()) {
            if (level.noSave) {
                return "saving is turned off, probably by a backup or /save-off";
            }
        }
        return null;
    }

    @Override
    public boolean save() {
        return server.saveEverything(true, false, true);
    }
}
