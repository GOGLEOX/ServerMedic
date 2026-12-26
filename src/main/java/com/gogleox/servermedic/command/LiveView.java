package com.gogleox.servermedic.command;

import com.gogleox.servermedic.MedicRuntime;
import com.gogleox.servermedic.permission.Action;
import com.gogleox.servermedic.permission.Gatekeeper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;
import java.util.UUID;

/** Keeps a health summary above the hotbar of players who asked for it, until they leave. */
public final class LiveView {
    private final Gatekeeper gatekeeper;
    private final Set<UUID> viewers = new HashSet<>();
    private long shownAt;

    public LiveView(Gatekeeper gatekeeper) {
        this.gatekeeper = gatekeeper;
    }

    boolean isOn(ServerPlayer player) {
        return viewers.contains(player.getUUID());
    }

    void set(ServerPlayer player, boolean on) {
        if (on) {
            viewers.add(player.getUUID());
        } else {
            viewers.remove(player.getUUID());
        }
    }

    public void forget(UUID player) {
        viewers.remove(player);
    }

    public void clear() {
        viewers.clear();
    }

    /** Sends an update if one is due. Permission is checked every time, so losing it ends the view. */
    public void refresh(MinecraftServer server, MedicRuntime runtime) {
        long now = System.nanoTime();
        long interval = runtime.config().monitoring().liveIntervalSeconds() * 1_000_000_000L;
        if (viewers.isEmpty() || now - shownAt < interval) {
            return;
        }
        shownAt = now;
        Report.Line line = Report.live(runtime.monitor(), now, runtime.config());
        for (Iterator<UUID> each = viewers.iterator(); each.hasNext(); ) {
            ServerPlayer player = server.getPlayerList().getPlayer(each.next());
            if (player == null || !gatekeeper.allows(player.createCommandSourceStack(), runtime, Action.VIEW)) {
                each.remove();
            } else {
                player.displayClientMessage(Chat.value(line), true);
            }
        }
    }
}
