package com.gogleox.servermedic.monitor;

import java.util.OptionalInt;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Picks the loaded entity count out of the game's debug line, which looks like
 * {@code Chunks[S] W: 529 E: 120,118,40,...}. The second number after {@code E:} is the loaded ones.
 *
 * <p>The game keeps this total but has no public method for it. The alternatives are counting every
 * entity each time or changing the game's access rules.
 */
final class EntityTotals {
    private static final Pattern LOADED = Pattern.compile(" E: \\d+,(\\d{1,9}),");

    private EntityTotals() {
    }

    /** Empty if the line looks different, for example because another mod changed it. */
    static OptionalInt parse(String debugLine) {
        Matcher matcher = LOADED.matcher(debugLine);
        return matcher.find() ? OptionalInt.of(Integer.parseInt(matcher.group(1))) : OptionalInt.empty();
    }
}
