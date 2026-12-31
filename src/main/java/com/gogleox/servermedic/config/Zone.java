package com.gogleox.servermedic.config;

/** An area that cleanup never touches, at any height. Both corners belong to it. */
public record Zone(String dimension, int minX, int minZ, int maxX, int maxZ) {

    /** Reads {@code minecraft:overworld -100 -100 100 100}, with the corners in any order. */
    static Zone parse(String text) {
        String[] words = text.split(" ");
        int x1 = Integer.parseInt(words[1]);
        int z1 = Integer.parseInt(words[2]);
        int x2 = Integer.parseInt(words[3]);
        int z2 = Integer.parseInt(words[4]);
        return new Zone(words[0], Math.min(x1, x2), Math.min(z1, z2), Math.max(x1, x2), Math.max(z1, z2));
    }

    public boolean contains(String where, double x, double z) {
        return dimension.equals(where) && x >= minX && x < maxX + 1.0 && z >= minZ && z < maxZ + 1.0;
    }

    @Override
    public String toString() {
        return dimension + " " + minX + " " + minZ + " " + maxX + " " + maxZ;
    }
}
