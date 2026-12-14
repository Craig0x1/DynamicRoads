package com.dynamicroads.road.path;

import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;

final class TerrainHeights {
    static TerrainSample sample(TerrainSampler terrain, int x, int z) {
        var generator = terrain.generator();
        var height = terrain.heightAccessor();
        var state = terrain.randomState();
        if (generator.getClass() == NoiseBasedChunkGenerator.class) {
            var column = generator.getBaseColumn(x, z, height, state);
            int surface = column.topBlockY() + 1;
            return new TerrainSample(surface, Math.min(surface, column.findTopSolidBlockY() + 1));
        }
        int surface = generator.getFirstFreeHeight(x, z, Heightmap.Types.WORLD_SURFACE_WG, height, state);
        int floor = generator.getFirstFreeHeight(x, z, Heightmap.Types.OCEAN_FLOOR_WG, height, state);
        return new TerrainSample(surface, Math.min(surface, floor));
    }
}
