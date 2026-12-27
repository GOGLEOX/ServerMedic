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
        /** @param id tells entities apart for as long as the server runs */
        void entity(int id, String type);

        void blockEntity(String type);
    }

    Found visit(String dimension, int x, int z, Visitor visitor);
}
