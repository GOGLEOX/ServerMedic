package com.gogleox.servermedic.intelligence;

import com.gogleox.servermedic.diagnostic.Spot;
import com.gogleox.servermedic.incident.Severity;

/**
 * Something worth a look.
 *
 * @param severity how bad the situation is, or NONE if it is only worth knowing
 * @param summary  one short line
 * @param measured the numbers behind it
 * @param meaning  what it may have to do with lag
 * @param advice   what to do next
 * @param limits   what the numbers can't tell
 * @param place    the chunk it is about, or null. The texts never contain coordinates
 */
public record Finding(
        Kind kind,
        Severity severity,
        Confidence confidence,
        String summary,
        String measured,
        String meaning,
        String advice,
        String limits,
        Spot place) {

    /** There is at most one finding of each kind. */
    public enum Kind {
        SLOW_TICKS("slow-ticks"),
        SPIKES("spikes"),
        RECURRING("recurring-lag"),
        MORE_ENTITIES("more-entities"),
        MORE_CHUNKS("more-chunks"),
        MORE_PLAYERS("more-players"),
        CROWDED_CHUNK("crowded-chunk"),
        MACHINES("machines"),
        ITEMS("items"),
        EXPERIENCE("experience"),
        PROJECTILES("projectiles"),
        MEMORY("memory"),
        MEMORY_CLEANUP("memory-cleanup"),
        CPU("cpu"),
        LAST_INCIDENT("last-incident"),
        UNEXPLAINED("unexplained");

        private final String word;

        Kind(String word) {
            this.word = word;
        }

        /** The name used in commands and reports. */
        public String word() {
            return word;
        }
    }
}
