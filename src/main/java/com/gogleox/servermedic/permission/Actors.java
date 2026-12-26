package com.gogleox.servermedic.permission;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.rcon.RconConsoleSource;
import net.minecraft.world.level.BaseCommandBlock;
import net.minecraftforge.common.util.FakePlayer;

/** Identifies the actor behind a Minecraft command source. */
public final class Actors {
    private Actors() {
    }

    public static Actor of(CommandSourceStack stack) {
        int level = level(stack);
        if (stack.source instanceof BaseCommandBlock) {
            return new Actor(Actor.Kind.COMMAND_BLOCK, level);
        }
        if (stack.getEntity() instanceof ServerPlayer player) {
            // Signs and "/execute as" can run a command as a player at a higher level than the
            // player holds. The player's own level is the most they get.
            int own = Math.min(level, player.server.getProfilePermissions(player.getGameProfile()));
            return new Actor(player instanceof FakePlayer ? Actor.Kind.FAKE_PLAYER : Actor.Kind.PLAYER, own);
        }
        if (stack.getEntity() != null) {
            return new Actor(Actor.Kind.OTHER, level);
        }
        if (stack.source instanceof RconConsoleSource) {
            return new Actor(Actor.Kind.RCON, level);
        }
        // Datapack functions also use the server as their source, but at function-permission-level.
        return new Actor(stack.source instanceof MinecraftServer ? Actor.Kind.CONSOLE : Actor.Kind.OTHER, level);
    }

    private static int level(CommandSourceStack stack) {
        int level = 4;
        while (level > 0 && !stack.hasPermission(level)) {
            level--;
        }
        return level;
    }
}
