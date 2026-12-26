package com.gogleox.servermedic.incident;

import com.gogleox.servermedic.incident.Incident.Kind;
import com.gogleox.servermedic.incident.Incident.State;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class AlertGateTest {
    private static final long COOLDOWN = 100;
    private final AlertGate gate = new AlertGate();

    private static Event event(long id, Event.Type type, Severity severity) {
        return new Event(type, IncidentsTest.incident(id, Kind.LAG, severity, State.OPEN, 0));
    }

    @Test
    void firstEventGoesOutAtOnceAndOnlyOnce() {
        Event first = event(1, Event.Type.OPENED, Severity.WARNING);
        gate.offer(first);
        assertSame(first, gate.take(5, COOLDOWN));
        assertNull(gate.take(6, COOLDOWN));
    }

    @Test
    void laterEventsWaitAndOnlyTheNewestIsSent() {
        gate.offer(event(1, Event.Type.OPENED, Severity.WARNING));
        gate.take(0, COOLDOWN);
        gate.offer(event(1, Event.Type.RECOVERED, Severity.WARNING));
        assertNull(gate.take(50, COOLDOWN));
        gate.offer(event(2, Event.Type.OPENED, Severity.WARNING));
        assertNull(gate.take(99, COOLDOWN));
        assertEquals(2, gate.take(100, COOLDOWN).incident().id());
        assertNull(gate.take(500, COOLDOWN));
    }

    @Test
    void oneCriticalAlertMaySkipTheWait() {
        gate.offer(event(1, Event.Type.OPENED, Severity.WARNING));
        gate.take(0, COOLDOWN);
        gate.offer(event(1, Event.Type.ESCALATED, Severity.CRITICAL));
        assertEquals(Event.Type.ESCALATED, gate.take(10, COOLDOWN).type());
        gate.offer(event(1, Event.Type.RECOVERED, Severity.CRITICAL));
        assertNull(gate.take(20, COOLDOWN));
        gate.offer(event(2, Event.Type.OPENED, Severity.CRITICAL));
        assertNull(gate.take(30, COOLDOWN));
        assertEquals(2, gate.take(110, COOLDOWN).incident().id());
    }
}
