package com.gogleox.servermedic.incident;

/** Something about an incident worth telling people. */
public record Event(Type type, Incident incident) {
    public enum Type {
        OPENED,
        ESCALATED,
        RECOVERED
    }
}
