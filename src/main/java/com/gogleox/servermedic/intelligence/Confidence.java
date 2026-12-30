package com.gogleox.servermedic.intelligence;

/** How sure it is that something is unusual. It says nothing about whether it causes lag. */
public enum Confidence {
    /** Old or incomplete data. */
    LOW,
    /** Measured now, with nothing to compare it to. */
    MODERATE,
    /** Measured now and clearly different from comparable samples. */
    HIGH
}
