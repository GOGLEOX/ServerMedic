package com.gogleox.servermedic.command;

import com.gogleox.servermedic.MedicRuntime;
import com.gogleox.servermedic.permission.Action;
import com.gogleox.servermedic.permission.Gatekeeper;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;

import java.util.Arrays;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Builds command nodes that check permission, so that no command can be added without a check. */
final class Nodes {
    private final Supplier<MedicRuntime> runtime;
    private final Gatekeeper gatekeeper;

    /** @param runtime returns null while no server is running */
    Nodes(Supplier<MedicRuntime> runtime, Gatekeeper gatekeeper) {
        this.runtime = runtime;
        this.gatekeeper = gatekeeper;
    }

    boolean allows(CommandSourceStack source, MedicRuntime current, Action action) {
        return gatekeeper.allows(source, current, action);
    }

    /** For work that ends later: whether the same server still runs and the permission still holds. */
    boolean stillAllows(CommandSourceStack source, MedicRuntime before, Action action) {
        return runtime.get() == before && allows(source, before, action);
    }

    LiteralArgumentBuilder<CommandSourceStack> node(String name, Action action, Handler handler) {
        return literal(name, action).executes(guarded(action, handler));
    }

    /** A word that anyone who may do one of these things can see. */
    LiteralArgumentBuilder<CommandSourceStack> literal(String name, Action... actions) {
        return Commands.literal(name).requires(visibleWith(actions));
    }

    <T> RequiredArgumentBuilder<CommandSourceStack, T> argument(String name, ArgumentType<T> type, Action action,
                                                                Handler handler) {
        return Commands.argument(name, type).executes(guarded(action, handler));
    }

    /**
     * Hides the command from anyone who may not use it. Datapack functions are parsed before the
     * server starts, when there is no config to check against, so everything passes at that point.
     */
    private Predicate<CommandSourceStack> visibleWith(Action... actions) {
        return source -> {
            MedicRuntime current = runtime.get();
            return current == null
                    || Arrays.stream(actions).anyMatch(action -> gatekeeper.allows(source, current, action));
        };
    }

    /** Checks again on every run, because functions skip the check above once they are loaded. */
    Command<CommandSourceStack> guarded(Action action, Handler handler) {
        return context -> {
            MedicRuntime current = runtime.get();
            if (current == null || !gatekeeper.allows(context.getSource(), current, action)) {
                throw failure("You don't have permission to do that.");
            }
            handler.run(context, current);
            return Command.SINGLE_SUCCESS;
        };
    }

    static CommandSyntaxException failure(String message) {
        return new SimpleCommandExceptionType(Component.literal(message)).create();
    }

    @FunctionalInterface
    interface Handler {
        void run(CommandContext<CommandSourceStack> context, MedicRuntime current) throws CommandSyntaxException;
    }
}
