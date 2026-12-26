package com.gogleox.servermedic.incident;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** The incidents still kept, oldest first. */
final class IncidentLog {
    private final List<Incident> incidents;
    private long nextId;

    IncidentLog(List<Incident> loaded, long nextId) {
        this.incidents = new ArrayList<>(loaded);
        this.nextId = nextId;
    }

    long takeId() {
        return nextId++;
    }

    long nextId() {
        return nextId;
    }

    /** Adds the incident or replaces the older version of it. */
    void put(Incident incident) {
        for (int i = incidents.size() - 1; i >= 0; i--) {
            if (incidents.get(i).id() == incident.id()) {
                incidents.set(i, incident);
                return;
            }
        }
        incidents.add(incident);
    }

    /**
     * Drops what is too old or too much. An open incident always stays.
     *
     * @return true if anything was dropped
     */
    boolean prune(Instant now, int days, int maximum) {
        Instant oldest = now.minus(Duration.ofDays(days));
        boolean dropped = incidents.removeIf(i -> !i.open() && i.lastBadAt().isBefore(oldest));
        for (int i = 0; incidents.size() > maximum && i < incidents.size(); ) {
            if (incidents.get(i).open()) {
                i++;
            } else {
                incidents.remove(i);
                dropped = true;
            }
        }
        return dropped;
    }

    Optional<Incident> find(long id) {
        return incidents.stream().filter(i -> i.id() == id).findFirst();
    }

    List<Incident> all() {
        return List.copyOf(incidents);
    }
}
