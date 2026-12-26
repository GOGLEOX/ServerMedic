package com.gogleox.servermedic.log;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EventLogTest {

    @Test
    void formatsFieldsAndQuotesOnlyWhenNeeded() {
        assertEquals("started version=1.0.0 config=\"not ok\" empty=\"\"",
                EventLog.format("started", "version", "1.0.0", "config", "not ok", "empty", ""));
    }

    @Test
    void valuesCannotForgeANewLogLineOrGrowWithoutLimit() {
        String line = EventLog.format("e", "v", "a\r\nstarted b=\"c\"", "long", "x".repeat(5000));

        assertEquals(1, line.lines().count());
        assertTrue(line.startsWith("e v=\"a started b='c'\" "));
        assertTrue(line.length() < 400);
    }
}
