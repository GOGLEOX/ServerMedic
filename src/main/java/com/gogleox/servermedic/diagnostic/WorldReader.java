package com.gogleox.servermedic.diagnostic;

/** Looks at one chunk that is already loaded. It must never load or keep one. */
public interface WorldReader {
    enum Found {
        /** Nothing was read. */
        UNLOADED,
        /** Loaded, but too far from players for entities to do anything. */
        LOADED,
        TICKING
    }

    interface Visitor {
        /**
         * @param id tells entities apart for as long as the server runs
         * @return false to stop reading the chunk
         */
        boolean entity(int id, String type);

        /**
         * @param position tells block entities apart within a dimension
         * @return false to stop reading the chunk
         */
        boolean blockEntity(long position, String type);
    }

    Found visit(String dimension, int x, int z, Visitor visitor);
}
