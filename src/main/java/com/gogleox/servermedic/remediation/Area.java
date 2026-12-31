package com.gogleox.servermedic.remediation;

/** Where to clean. There is no way to ask for every dimension at once. */
public record Area(Kind kind, String dimension, double x, double y, double z, int size) {
    public static final int MAX_RADIUS = 128;

    public enum Kind {
        RADIUS,
        CHUNK,
        DIMENSION
    }

    public static Area radius(String dimension, double x, double y, double z, int radius) {
        return new Area(Kind.RADIUS, dimension, x, y, z, radius);
    }

    public static Area chunk(String dimension, int x, int z) {
        return new Area(Kind.CHUNK, dimension, x, 0, z, 0);
    }

    public static Area dimension(String dimension) {
        return new Area(Kind.DIMENSION, dimension, 0, 0, 0, 0);
    }

    boolean contains(double atX, double atY, double atZ) {
        return switch (kind) {
            case DIMENSION -> true;
            case CHUNK -> chunkOf(atX) == (int) x && chunkOf(atZ) == (int) z;
            case RADIUS -> square(atX - x) + square(atY - y) + square(atZ - z) <= square(size);
        };
    }

    int minChunkX() {
        return kind == Kind.CHUNK ? (int) x : chunkOf(x - size);
    }

    int maxChunkX() {
        return kind == Kind.CHUNK ? (int) x : chunkOf(x + size);
    }

    int minChunkZ() {
        return kind == Kind.CHUNK ? (int) z : chunkOf(z - size);
    }

    int maxChunkZ() {
        return kind == Kind.CHUNK ? (int) z : chunkOf(z + size);
    }

    private static int chunkOf(double block) {
        return (int) Math.floor(block / 16);
    }

    private static double square(double value) {
        return value * value;
    }

    /** The same words the command takes. */
    @Override
    public String toString() {
        return switch (kind) {
            case DIMENSION -> "dimension " + dimension;
            case CHUNK -> "chunk " + dimension + " " + (int) x + " " + (int) z;
            case RADIUS -> "radius " + dimension + " " + (int) Math.floor(x) + " " + (int) Math.floor(y) + " "
                    + (int) Math.floor(z) + " " + size;
        };
    }
}
