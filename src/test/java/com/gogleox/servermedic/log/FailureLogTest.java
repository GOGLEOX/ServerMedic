package com.gogleox.servermedic.log;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FailureLogTest {
    private long now;

    @Test
    void repeatsAreCountedButLoggedOnlyNowAndThen() {
        FailureLog log = new FailureLog(() -> now);
        assertTrue(log.record(new IllegalStateException("a")));
        assertFalse(log.record(new IllegalStateException("b")));
        assertTrue(log.record(new IllegalArgumentException()));

        now += 301_000_000_000L;
        assertTrue(log.record(new IllegalArgumentException()));
        assertEquals(4, log.count());
        assertEquals("IllegalArgumentException", log.last());
    }
}
