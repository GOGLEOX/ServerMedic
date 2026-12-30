package com.gogleox.servermedic.integration;

import net.minecraft.commands.CommandSourceStack;
import net.minecraftforge.fml.ModList;

/**
 * Tells whether the spark profiler can be used. Server Medic only knows its commands by name. It never
 * runs them and doesn't use spark's code.
 */
public final class Spark {
    /** The version these commands were tried with. */
    public static final String TESTED = "1.10.53";
    private static final String ID = "spark";

    public enum State {
        /** Not installed. */
        ABSENT,
        /** Installed, but its command isn't there. */
        NO_COMMAND,
        /** Installed in a version that wasn't tried, so its commands may differ. */
        UNTESTED,
        READY
    }

    public record Found(State state, String version) {
    }

    private Spark() {
    }

    public static Found find(CommandSourceStack source) {
        String version = ModList.get().getModContainerById(ID)
                .map(mod -> mod.getModInfo().getVersion().toString()).orElse(null);
        boolean command = source.getServer().getCommands().getDispatcher().getRoot().getChild(ID) != null;
        return new Found(state(version, command), version);
    }

    static State state(String version, boolean command) {
        if (version == null) {
            return State.ABSENT;
        }
        if (!command) {
            return State.NO_COMMAND;
        }
        return version.equals(TESTED) ? State.READY : State.UNTESTED;
    }
}
