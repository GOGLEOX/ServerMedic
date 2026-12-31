package com.gogleox.servermedic.remediation;

/** Why something is kept. When several apply, the first one here is the one that gets reported. */
public enum Protection {
    PLAYER("players"),
    VILLAGER("villagers and traders"),
    BOSS("bosses"),
    DECORATION("armor stands, frames and displays"),
    STORAGE("things that hold items"),
    RIDING("riding or carrying something"),
    TAMED("tamed, or could belong to someone"),
    LEASHED("on a leash"),
    NAMED("named"),
    EQUIPPED("wearing or holding something"),
    RARE("rare kinds"),
    PERSISTENT("set to stay"),
    OWNED("dropped or shot by someone"),
    MODDED("from a mod"),
    SPECIAL("items with extra data or a rarity"),
    MARKED("set up by a command, datapack or mod"),
    UNLISTED("not something Server Medic removes"),
    CONFIGURED("protected in the config"),
    ZONE("in a protected zone"),
    MOVING("still moving"),
    NEAR_PLAYER("close to a player"),
    AGE_UNKNOWN("unknown age"),
    RECENT("not old enough");

    private final String text;

    Protection(String text) {
        this.text = text;
    }

    public String text() {
        return text;
    }
}
