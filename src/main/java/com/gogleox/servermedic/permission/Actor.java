package com.gogleox.servermedic.permission;

/** Who is asking, reduced to what a permission decision needs. */
public record Actor(Kind kind, int level) {

    public enum Kind {
        CONSOLE(true),
        RCON(true),
        PLAYER(true),
        FAKE_PLAYER(false),
        COMMAND_BLOCK(false),
        OTHER(false);

        private final boolean operator;

        Kind(boolean operator) {
            this.operator = operator;
        }

        /** Whether a person is behind the command, as opposed to a block, function or machine. */
        boolean operator() {
            return operator;
        }
    }
}
