package com.gogleox.servermedic.remediation;

import java.util.List;
import java.util.UUID;

/** The world as cleanup sees it. Nothing here may load a chunk or keep one loaded. */
public interface Realm {
    /** @return true if a chunk is fully loaded */
    boolean isLoaded(String dimension, int chunkX, int chunkZ);

    /** All fully loaded chunks as {x, z}. */
    List<int[]> loadedChunks(String dimension);

    /**
     * The entities of one chunk that belong to a category in the widest sense, whether or not they may
     * be removed.
     *
     * @return at most {@code limit} IDs, or null if the chunk isn't loaded
     */
    List<UUID> list(String dimension, int chunkX, int chunkZ, Category category, int limit);

    /**
     * Looks an entity up again and describes it.
     *
     * @param protectedTags tags of entity types and items to look for
     * @return null if it is gone, dead or in a chunk that isn't loaded
     */
    Facts look(String dimension, UUID id, List<String> protectedTags);

    /** Removes an entity without drops or a death. @return whether it is really gone */
    boolean remove(String dimension, UUID id);

    /** Whether a chunk is registered the way /forceload does it. */
    boolean isForced(String dimension, int chunkX, int chunkZ);

    /** Takes back that registration. The game decides when to unload the chunk. */
    boolean release(String dimension, int chunkX, int chunkZ);

    /** @return why the world can't be saved right now, or null */
    String saveProblem();

    /** Saves like /save-all. @return false if the game reports a failure */
    boolean save();
}
