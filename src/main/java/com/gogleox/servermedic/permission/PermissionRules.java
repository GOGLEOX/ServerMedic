package com.gogleox.servermedic.permission;

import com.gogleox.servermedic.config.MedicConfig.Permissions;

/** Decides who may do what, from operator levels and, if there is one, a permission mod's answer. */
public record PermissionRules(Permissions levels) {

    /** What a permission mod said about a player. */
    public enum Answer {
        /** No permission mod is in use, or this isn't a player. */
        NONE,
        ALLOW,
        DENY,
        /** The permission mod threw an error. */
        FAILED
    }

    public boolean allows(Actor actor, Action action) {
        if (action.sensitive() && !actor.kind().operator()) {
            return false;
        }
        return actor.level() >= action.requiredLevel(levels);
    }

    /**
     * A permission mod can open up viewing to players who aren't operators. For sensitive actions it
     * can only say no, so a mistake there can't hand out more than the operator level does.
     */
    public boolean allows(Actor actor, Action action, Answer answer) {
        return switch (answer) {
            case NONE -> allows(actor, action);
            case ALLOW -> !action.sensitive() || allows(actor, action);
            case DENY -> false;
            case FAILED -> !action.sensitive() && allows(actor, action);
        };
    }
}
