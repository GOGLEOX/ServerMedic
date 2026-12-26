package com.gogleox.servermedic.permission;

import com.gogleox.servermedic.MedicRuntime;
import com.gogleox.servermedic.permission.PermissionRules.Answer;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.server.permission.PermissionAPI;
import net.minecraftforge.server.permission.events.PermissionGatherEvent;
import net.minecraftforge.server.permission.handler.DefaultPermissionHandler;
import net.minecraftforge.server.permission.nodes.PermissionNode;
import net.minecraftforge.server.permission.nodes.PermissionTypes;

import java.util.EnumMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Answers every permission question. Permission mods such as LuckPerms are reached through Forge's
 * permission API, so none of them is needed or named here.
 */
public final class Gatekeeper {
    private final Map<Action, PermissionNode<Boolean>> nodes = new EnumMap<>(Action.class);

    /** @param runtime returns null while no server is running */
    public Gatekeeper(Supplier<MedicRuntime> runtime) {
        for (Action action : Action.values()) {
            // A permission mod falls back to this when nobody has set the permission.
            nodes.put(action, new PermissionNode<>("servermedic", action.nodeName(), PermissionTypes.BOOLEAN,
                    (player, id, context) -> {
                        MedicRuntime current = runtime.get();
                        return player != null && current != null
                                && rules(current).allows(Actors.of(player.createCommandSourceStack()), action);
                    }));
        }
    }

    public void register(PermissionGatherEvent.Nodes event) {
        nodes.values().forEach(event::addNodes);
    }

    public boolean allows(CommandSourceStack source, MedicRuntime runtime, Action action) {
        Answer answer = source.getEntity() instanceof ServerPlayer player
                ? ask(player, runtime, action)
                : Answer.NONE;
        return rules(runtime).allows(Actors.of(source), action, answer);
    }

    private Answer ask(ServerPlayer player, MedicRuntime runtime, Action action) {
        if (!runtime.config().permissions().luckPermsEnabled()
                || DefaultPermissionHandler.IDENTIFIER.equals(PermissionAPI.getActivePermissionHandler())) {
            return Answer.NONE;
        }
        try {
            return PermissionAPI.getPermission(player, nodes.get(action)) ? Answer.ALLOW : Answer.DENY;
        } catch (RuntimeException e) {
            runtime.reportFailure(e);
            return Answer.FAILED;
        }
    }

    private static PermissionRules rules(MedicRuntime runtime) {
        return new PermissionRules(runtime.config().permissions());
    }
}
