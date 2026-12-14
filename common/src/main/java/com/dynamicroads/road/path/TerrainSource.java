package com.dynamicroads.road.path;

/**
 * Read-only, thread-safe view of the noise-only terrain queries the planners use. Keeping this
 * narrow lets the search, the smoothing pass and the final validation share one sampling contract,
 * and lets tests drive them without a live server level.
 */
public interface TerrainSource {
    TerrainSample sample(int x, int z);

    default String biomeAt(int x, int y, int z) {
        return "";
    }

    /** Lowest buildable block, inclusive. */
    int minY();

    /** One past the highest buildable block. */
    int maxY();

    /** True when the noise biome at this column is an ocean. */
    default boolean isOcean(int x, int z) {
        return false;
    }

    /** True when the noise biome at this column is a river. */
    default boolean isRiver(int x, int z) {
        return false;
    }
}
