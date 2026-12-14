package com.dynamicroads.road.path;

import net.minecraft.world.level.levelgen.Heightmap;

final class TerrainHeights {
    static TerrainSample sample(TerrainSampler terrain, int x, int z) {
        var generator = terrain.generator();
        var height = terrain.heightAccessor();
        var state = terrain.randomState();
        int surface = generator.getFirstFreeHeight(x, z, Heightmap.Types.WORLD_SURFACE_WG, height, state);
        int floor = generator.getFirstFreeHeight(x, z, Heightmap.Types.OCEAN_FLOOR_WG, height, state);
        return new TerrainSample(surface, Math.min(surface, floor));
    }
}
