package com.gogleox.servermedic;

import com.gogleox.servermedic.command.AlertSender;
import com.gogleox.servermedic.command.LiveView;
import com.gogleox.servermedic.command.MedicCommand;
import com.gogleox.servermedic.diagnostic.LevelReader;
import com.gogleox.servermedic.diagnostic.LoadedChunks;
import com.gogleox.servermedic.diagnostic.Scans;
import com.gogleox.servermedic.monitor.WorldProbe;
import com.gogleox.servermedic.permission.Gatekeeper;
import com.gogleox.servermedic.remediation.LevelRealm;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.item.ItemTossEvent;
import net.minecraftforge.event.entity.living.LivingDropsEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.level.ChunkEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.event.server.ServerAboutToStartEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.server.permission.events.PermissionGatherEvent;

import java.nio.file.Path;

/** Forge entry point. Everything else hangs off the runtime of the current server. */
@Mod(ServerMedic.ID)
public final class ServerMedic {
    public static final String ID = "servermedic";

    private final String version;
    private final Gatekeeper gatekeeper = new Gatekeeper(this::runtime);
    private final LiveView live = new LiveView(gatekeeper);
    private final AlertSender alerts = new AlertSender(gatekeeper);
    private final LoadedChunks chunks = new LoadedChunks();
    private volatile MedicRuntime runtime;

    public ServerMedic(FMLJavaModLoadingContext context) {
        version = context.getContainer().getModInfo().getVersion().toString();
        MinecraftForge.EVENT_BUS.register(this);
    }

    @SubscribeEvent
    public void onServerAboutToStart(ServerAboutToStartEvent event) {
        Path world = event.getServer().getWorldPath(LevelResource.ROOT);
        runtime = MedicRuntime.start(version,
                world.resolve("serverconfig"),
                FMLPaths.GAMEDIR.get().resolve("defaultconfigs"),
                world.resolve(ID),
                new WorldProbe(event.getServer()),
                new Scans(chunks, new LevelReader(event.getServer()), System::nanoTime),
                new LevelRealm(event.getServer(), chunks));
    }

    /** Fires before the server starts and again on every datapack reload, so it only takes a getter. */
    @SubscribeEvent
    public void onRegisterCommands(RegisterCommandsEvent event) {
        new MedicCommand(this::runtime, gatekeeper, live).register(event.getDispatcher());
    }

    /** Runs before other mods' tick handlers and {@link #onTickEnd} after them, so both are timed. */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onTickStart(TickEvent.ServerTickEvent event) {
        MedicRuntime current = runtime;
        if (event.phase == TickEvent.Phase.START && current != null) {
            current.tickStarted();
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onTickEnd(TickEvent.ServerTickEvent event) {
        MedicRuntime current = runtime;
        if (event.phase == TickEvent.Phase.END && current != null) {
            current.tickEnded(due -> {
                alerts.send(event.getServer(), current, due);
                live.refresh(event.getServer(), current);
            });
        }
    }

    @SubscribeEvent
    public void onGatherPermissions(PermissionGatherEvent.Nodes event) {
        gatekeeper.register(event);
    }

    @SubscribeEvent
    public void onPlayerJoined(PlayerEvent.PlayerLoggedInEvent event) {
        MedicRuntime current = runtime;
        if (current != null && event.getEntity() instanceof ServerPlayer player) {
            alerts.greet(player, current);
        }
    }

    @SubscribeEvent
    public void onPlayerLeft(PlayerEvent.PlayerLoggedOutEvent event) {
        live.forget(event.getEntity().getUUID());
    }

    @SubscribeEvent
    public void onChunkLoaded(ChunkEvent.Load event) {
        if (event.getLevel() instanceof ServerLevel level) {
            ChunkPos position = event.getChunk().getPos();
            chunks.loaded(level.dimension().location().toString(), position.x, position.z);
        }
    }

    @SubscribeEvent
    public void onChunkUnloaded(ChunkEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) {
            ChunkPos position = event.getChunk().getPos();
            chunks.unloaded(level.dimension().location().toString(), position.x, position.z);
        }
    }

    @SubscribeEvent
    public void onLevelUnloaded(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) {
            chunks.dimensionUnloaded(level.dimension().location().toString());
        }
    }

    /** Remembers which items a player dropped, so that a cleanup leaves them alone. */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onItemTossed(ItemTossEvent event) {
        if (!event.getPlayer().level().isClientSide) {
            LevelRealm.markPlayerDrop(event.getEntity());
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onDeathDrops(LivingDropsEvent event) {
        if (event.getEntity() instanceof ServerPlayer) {
            event.getDrops().forEach(LevelRealm::markPlayerDrop);
        }
    }

    @SubscribeEvent
    public void onServerStopped(ServerStoppedEvent event) {
        MedicRuntime stopping = runtime;
        runtime = null;
        live.clear();
        chunks.clear();
        if (stopping != null) {
            stopping.stop();
        }
    }

    private MedicRuntime runtime() {
        return runtime;
    }
}
