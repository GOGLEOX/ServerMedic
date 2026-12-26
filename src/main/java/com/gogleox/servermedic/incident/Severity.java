package com.gogleox.servermedic.incident;

import com.gogleox.servermedic.config.MedicConfig.Alerts;

/** How a value compares to the alert limits in the config. */
public enum Severity {
    /** Nothing to compare, or not measured. */
    NONE,
    GOOD,
    WARNING,
    CRITICAL;

    public static Severity ofTps(double tps, Alerts limits) {
        if (tps < limits.criticalTps()) {
            return CRITICAL;
        }
        return tps < limits.warningTps() ? WARNING : GOOD;
    }

    public static Severity ofTickTime(long nanos, Alerts limits) {
        double ms = nanos / 1e6;
        if (ms > limits.criticalMspt()) {
            return CRITICAL;
        }
        return ms > limits.warningMspt() ? WARNING : GOOD;
    }

    public Severity or(Severity other) {
        return compareTo(other) >= 0 ? this : other;
    }
}
