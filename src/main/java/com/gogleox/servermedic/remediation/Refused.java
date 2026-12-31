package com.gogleox.servermedic.remediation;

/** A request that isn't carried out. The message is meant for the person who asked. */
public final class Refused extends Exception {
    private static final long serialVersionUID = 1;

    public Refused(String message) {
        super(message, null, false, false);
    }
}
