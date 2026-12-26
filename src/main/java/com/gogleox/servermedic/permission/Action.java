package com.gogleox.servermedic.permission;

import com.gogleox.servermedic.config.MedicConfig.Permissions;

import java.util.function.ToIntFunction;

/** Everything Server Medic asks permission for. */
public enum Action {
    VIEW("view", false, Permissions::view),
    ALERTS("alerts", false, Permissions::alert),
    DIAGNOSE("diagnose", false, Permissions::diagnose),
    TELEPORT("teleport", false, Permissions::teleport),
    REPORT("report", false, Permissions::report),
    REMEDIATE("remediate", true, Permissions::remediate),
    AUDIT("audit", false, Permissions::audit),
    CONFIGURE("configure", true, Permissions::configure),
    OVERRIDE("override", true, Permissions::overrideProtection),
    EMERGENCY("emergency", true, Permissions::remediate);

    private final String nodeName;
    private final boolean sensitive;
    private final ToIntFunction<Permissions> level;

    Action(String name, boolean sensitive, ToIntFunction<Permissions> level) {
        this.nodeName = name;
        this.sensitive = sensitive;
        this.level = level;
    }

    /** The part after {@code servermedic.} */
    public String nodeName() {
        return nodeName;
    }

    /** True for actions that change the world or the mod's settings. */
    public boolean sensitive() {
        return sensitive;
    }

    int requiredLevel(Permissions permissions) {
        return level.applyAsInt(permissions);
    }
}
