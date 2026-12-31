package com.gogleox.servermedic.remediation;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Exactly what a confirmation would allow.
 *
 * @param category   null unless this is a cleanup, as are area and filter
 * @param candidates the only entities that may be removed
 * @param kept       how many were left out of the candidates, by reason
 * @param partial    why more may be there than was looked at, or null if everything was looked at
 * @param token      what confirms it, once
 * @param expiresAt  on the monotonic clock
 */
public record Plan(long id, Act act, String owner, int generation, Instant previewed, Category category, Area area,
                   Filter filter, List<Candidate> candidates, Map<Protection, Integer> kept, String partial,
                   String token, long expiresAt) {

    /** What a confirmation starts. */
    public enum Act {
        CLEAR,
        UNFORCE,
        SAVE;

        public String word() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** @param mark what it was at the time, so that a pile that grew since isn't mistaken for it */
    public record Candidate(UUID id, String type, String mark) {
    }

    /** What it does, in the words of the command. */
    public String describe() {
        return switch (act) {
            case CLEAR -> category.word() + " " + area + (filter.toString().isEmpty() ? "" : " " + filter);
            case UNFORCE -> area.toString();
            case SAVE -> "world";
        };
    }
}
