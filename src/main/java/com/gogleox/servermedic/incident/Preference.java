package com.gogleox.servermedic.incident;

import java.util.Set;
import java.util.TreeSet;

/**
 * How one admin wants to hear about incidents.
 *
 * @param minimum      the lowest severity they are told about
 * @param toldThrough  incidents up to this number were already reported to them in full
 * @param readThrough  incidents up to this number are acknowledged
 * @param acknowledged the ones above that they acknowledged one by one
 */
public record Preference(
        boolean subscribed,
        Severity minimum,
        long toldThrough,
        long readThrough,
        Set<Long> acknowledged) {

    static final Preference DEFAULT = new Preference(true, Severity.WARNING, 0, 0, Set.of());

    public Preference {
        acknowledged = Set.copyOf(acknowledged);
    }

    public Preference withSubscribed(boolean value) {
        return new Preference(value, minimum, toldThrough, readThrough, acknowledged);
    }

    public Preference withMinimum(Severity value) {
        return new Preference(subscribed, value, toldThrough, readThrough, acknowledged);
    }

    Preference withToldThrough(long id) {
        return new Preference(subscribed, minimum, Math.max(toldThrough, id), readThrough, acknowledged);
    }

    Preference withRead(long id) {
        Set<Long> more = new TreeSet<>(acknowledged);
        more.add(id);
        return new Preference(subscribed, minimum, toldThrough, readThrough, more);
    }

    Preference withReadThrough(long id) {
        Set<Long> rest = new TreeSet<>(acknowledged);
        rest.removeIf(each -> each <= id);
        return new Preference(subscribed, minimum, toldThrough, Math.max(readThrough, id), rest);
    }

    public boolean hasRead(Incident incident) {
        return incident.id() <= readThrough || acknowledged.contains(incident.id());
    }

    boolean covers(Incident incident) {
        return subscribed && incident.severity().compareTo(minimum) >= 0;
    }

    /** Whether to send this event. Acknowledging an incident silences it unless it gets worse. */
    public boolean wants(Event event) {
        return covers(event.incident())
                && (event.type() == Event.Type.ESCALATED || !hasRead(event.incident()));
    }
}
