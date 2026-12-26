package com.gogleox.servermedic.incident;

/**
 * Spaces out alerts of one kind. An event that comes too soon is held back and sent when the cooldown
 * ends, and a newer event replaces it. One critical alert per cooldown may skip the wait.
 */
final class AlertGate {
    private boolean sentAny;
    private long sentAt;
    private boolean skipped;
    private Event held;

    void offer(Event event) {
        held = event;
    }

    /** The event to send now, or null. */
    Event take(long now, long cooldownNanos) {
        if (held == null) {
            return null;
        }
        boolean ready = !sentAny || now - sentAt >= cooldownNanos;
        boolean urgent = held.type() != Event.Type.RECOVERED && held.incident().severity() == Severity.CRITICAL;
        if (!ready && (!urgent || skipped)) {
            return null;
        }
        Event next = held;
        held = null;
        sentAny = true;
        sentAt = now;
        skipped = !ready;
        return next;
    }
}
