package com.gogleox.servermedic.log;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Writes one-line {@code event key=value} entries to the server log. */
public final class EventLog {
    private static final Logger LOGGER = LoggerFactory.getLogger("ServerMedic");
    private static final int MAX_VALUE_LENGTH = 300;

    private EventLog() {
    }

    public static void info(String event, Object... fields) {
        LOGGER.info("{}", format(event, fields));
    }

    public static void warn(String event, Object... fields) {
        LOGGER.warn("{}", format(event, fields));
    }

    static String format(String event, Object... fields) {
        StringBuilder line = new StringBuilder(event);
        for (int i = 0; i + 1 < fields.length; i += 2) {
            line.append(' ').append(fields[i]).append('=').append(value(String.valueOf(fields[i + 1])));
        }
        return line.toString();
    }

    /** Quotes values with spaces and drops control characters, so one event is always one line. */
    private static String value(String raw) {
        String clean = raw.replaceAll("\\p{Cntrl}+", " ").strip();
        if (clean.length() > MAX_VALUE_LENGTH) {
            clean = clean.substring(0, MAX_VALUE_LENGTH) + "...";
        }
        boolean plain = !clean.isEmpty() && clean.chars().noneMatch(c -> c == ' ' || c == '"' || c == '=');
        return plain ? clean : '"' + clean.replace("\"", "'") + '"';
    }
}
