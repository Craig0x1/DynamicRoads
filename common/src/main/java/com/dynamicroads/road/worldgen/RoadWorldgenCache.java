package com.dynamicroads.road.worldgen;

import com.dynamicroads.road.graph.RoadPlacementSnapshot;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Read-mostly cache for worldgen workers and chunk-load fallback placement.
 */
public final class RoadWorldgenCache {
    private static final Map<ResourceKey<Level>, RoadPlacementSnapshot> SNAPSHOTS = new ConcurrentHashMap<>();

    private RoadWorldgenCache() {
    }

    public static RoadPlacementSnapshot get(ResourceKey<Level> dimension) {
        return SNAPSHOTS.getOrDefault(dimension, RoadPlacementSnapshot.empty());
    }

    public static void put(ResourceKey<Level> dimension, RoadPlacementSnapshot snapshot) {
        SNAPSHOTS.put(dimension, snapshot);
    }

    public static void clear() {
        SNAPSHOTS.clear();
    }
}
