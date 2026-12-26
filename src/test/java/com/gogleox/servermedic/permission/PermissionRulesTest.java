package com.gogleox.servermedic.permission;

import com.gogleox.servermedic.config.ConfigParser;
import com.gogleox.servermedic.config.MedicConfig;
import com.gogleox.servermedic.permission.Actor.Kind;
import com.gogleox.servermedic.permission.PermissionRules.Answer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PermissionRulesTest {
    private final PermissionRules permissions =
            new PermissionRules(ConfigParser.parse(Map.of()).config().orElseThrow().permissions());

    @Test
    void levelDecides() {
        assertFalse(permissions.allows(new Actor(Kind.PLAYER, 1), Action.VIEW));
        assertTrue(permissions.allows(new Actor(Kind.PLAYER, 2), Action.VIEW));
        assertFalse(permissions.allows(new Actor(Kind.PLAYER, 3), Action.CONFIGURE));
        assertTrue(permissions.allows(new Actor(Kind.PLAYER, 4), Action.CONFIGURE));
    }

    /** Datapack functions look like the console but run at a lower level. */
    @Test
    void consoleIsHeldToItsLevelToo() {
        assertTrue(permissions.allows(new Actor(Kind.CONSOLE, 4), Action.REMEDIATE));
        assertFalse(permissions.allows(new Actor(Kind.CONSOLE, 2), Action.REMEDIATE));
    }

    @ParameterizedTest
    @EnumSource(value = Kind.class, names = {"FAKE_PLAYER", "COMMAND_BLOCK", "OTHER"})
    void automatedSourcesCanLookButNeverChangeAnything(Kind kind) {
        Actor actor = new Actor(kind, 4);
        for (Action action : Action.values()) {
            assertEquals(!action.sensitive(), permissions.allows(actor, action), action.name());
        }
    }

    @Test
    void rejectedConfigLimitsEveryActionToOwners() {
        PermissionRules locked = new PermissionRules(MedicConfig.safeFallback().permissions());
        for (Action action : Action.values()) {
            assertFalse(locked.allows(new Actor(Kind.PLAYER, 3), action), action.name());
            assertTrue(locked.allows(new Actor(Kind.PLAYER, 4), action), action.name());
        }
    }

    @Test
    void permissionModsCanOpenViewingButNotSensitiveActions() {
        Actor guest = new Actor(Kind.PLAYER, 0);
        assertTrue(permissions.allows(guest, Action.VIEW, Answer.ALLOW));
        assertTrue(permissions.allows(guest, Action.DIAGNOSE, Answer.ALLOW));
        for (Action action : Action.values()) {
            if (action.sensitive()) {
                assertFalse(permissions.allows(guest, action, Answer.ALLOW), action.name());
            }
        }
        assertTrue(permissions.allows(new Actor(Kind.PLAYER, 4), Action.CONFIGURE, Answer.ALLOW));
    }

    @Test
    void aDenialAlwaysWins() {
        for (Action action : Action.values()) {
            assertFalse(permissions.allows(new Actor(Kind.PLAYER, 4), action, Answer.DENY), action.name());
        }
    }

    @Test
    void whenThePermissionModFailsSensitiveActionsStop() {
        Actor owner = new Actor(Kind.PLAYER, 4);
        for (Action action : Action.values()) {
            assertEquals(!action.sensitive(), permissions.allows(owner, action, Answer.FAILED), action.name());
        }
        assertFalse(permissions.allows(new Actor(Kind.PLAYER, 0), Action.VIEW, Answer.FAILED));
    }
}
