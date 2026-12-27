package com.gogleox.servermedic.diagnostic;

/**
 * A chunk with a lot in it.
 *
 * @param count  how many entities or block entities it holds
 * @param mostly the most common type among them
 * @param ofThat how many there are of that type
 */
public record Spot(String dimension, int x, int z, boolean ticking, int count, String mostly, int ofThat) {
}
