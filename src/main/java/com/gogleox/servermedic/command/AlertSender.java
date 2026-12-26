package com.gogleox.servermedic.command;

import com.gogleox.servermedic.MedicRuntime;
import com.gogleox.servermedic.incident.Event;
import com.gogleox.servermedic.incident.Incidents;
import com.gogleox.servermedic.permission.Action;
import com.gogleox.servermedic.permission.Gatekeeper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;

/** Tells admins about incidents in chat, if they may see them and want to. */
public final class AlertSender {
    private final Gatekeeper gatekeeper;

    public AlertSender(Gatekeeper gatekeeper) {
        this.gatekeeper = gatekeeper;
    }

    public void send(MinecraftServer server, MedicRuntime runtime, List<Event> events) {
        if (events.isEmpty() || !runtime.config().alerts().enabled()) {
            return;
        }
        Incidents incidents = runtime.incidents();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (!allowed(player, runtime)) {
                continue;
            }
            for (Event event : events) {
                if (incidents.preference(player.getUUID()).wants(event)) {
                    player.sendSystemMessage(alert(event));
                    incidents.delivered(player.getUUID());
                }
            }
        }
    }

    /** Sums up what happened while the player was away. */
    public void greet(ServerPlayer player, MedicRuntime runtime) {
        if (!runtime.config().alerts().enabled() || !runtime.config().alerts().offlineSummaries()
                || !allowed(player, runtime)) {
            return;
        }
        runtime.incidents().takeSummary(player.getUUID()).ifPresent(summary ->
                player.sendSystemMessage(Chat.note("[Server Medic] ")
                        .append(Chat.warning(IncidentText.summary(summary)))
                        .append(" ")
                        .append(summary.missed().size() == 1
                                ? Chat.run("[details]", "/medic incident " + summary.missed().get(0).id())
                                : Chat.run("[show]", "/medic incidents"))));
    }

    private boolean allowed(ServerPlayer player, MedicRuntime runtime) {
        return gatekeeper.allows(player.createCommandSourceStack(), runtime, Action.ALERTS);
    }

    private static Component alert(Event event) {
        String details = "/medic incident " + event.incident().id();
        return Chat.note("[Server Medic] ")
                .append(Chat.value(IncidentText.alert(event)))
                .append(" ")
                .append(Chat.run("[details]", details));
    }
}
