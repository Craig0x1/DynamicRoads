package com.dynamicroads.road.worldgen;

import com.dynamicroads.road.RoadNetworkService;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.structure.StructureStart;

import java.util.List;

/**
 * Loader/Mixin-facing entry points. The structure-start hook can fire on a worldgen worker thread,
 * so the chunk's start map is only read once control is handed back to the server thread; that is
 * the same thread on which vanilla itself consumes the map.
 */
public final class RoadStructureHooks {
    private RoadStructureHooks() {
    }

    public static void onStructureStartsAvailable(ServerLevel level, ChunkAccess chunk) {
        level.getServer().execute(() -> {
            List<StructureStart> starts = List.copyOf(chunk.getAllStarts().values());
            for (StructureStart start : starts) {
                RoadNetworkService.onStructureStart(level, start);
            }
        });
    }

    public static void onChunkLoaded(ServerLevel level, ChunkAccess chunk, boolean newChunk) {
        long chunkKey = chunk.getPos().pack();
        boolean hasStarts = !chunk.getAllStarts().isEmpty();
        boolean hasRoads = RoadWorldgenCache.get(level.dimension()).hasPlacementNodes(chunkKey);
        if (!hasStarts && !hasRoads) {
            return;
        }
        level.getServer().execute(() -> {
            for (StructureStart start : List.copyOf(chunk.getAllStarts().values())) {
                RoadNetworkService.onStructureStart(level, start);
            }
            RoadNetworkService.onChunkLoaded(level, chunkKey, newChunk);
        });
    }
}
