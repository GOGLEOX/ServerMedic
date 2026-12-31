package com.gogleox.servermedic.remediation;

import java.util.function.BooleanSupplier;

/**
 * Who asked for something.
 *
 * @param id      {@code console}, {@code rcon} or {@code player:} and their UUID
 * @param allowed whether they are still here and may still do this, asked again while work goes on
 */
public record Operator(String id, BooleanSupplier allowed) {
}
