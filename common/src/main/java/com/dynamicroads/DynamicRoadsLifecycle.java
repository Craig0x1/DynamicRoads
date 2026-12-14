package com.dynamicroads;

import com.dynamicroads.road.RoadNetworkService;
import com.dynamicroads.road.worldgen.RoadStructureHooks;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;

import java.nio.file.Path;

/**
 * Loader-neutral entry points for the loader event hooks.
 *
 * <p>Each hook is isolated: a failure in discovery, planning, or placement is logged instead of
 * escaping into server startup, the tick loop, or chunk loading. Fatal VM errors (out of memory,
 * stack overflow) still propagate. The road service is untouched and still owns all scheduling
 * decisions.</p>
 */
public final class DynamicRoadsLifecycle {
    private DynamicRoadsLifecycle() {
    }

    public static void configure(Path configDirectory) {
        guard("config load", () -> RoadNetworkService.configure(configDirectory));
    }

    public static void serverStarted(MinecraftServer server) {
        guard("server start", () -> {
            ServerLevel overworld = server.overworld();
            if (overworld != null) {
                RoadNetworkService.onServerStarted(overworld);
            }
        });
    }

    public static void serverTick(MinecraftServer server) {
        guard("server tick", () -> {
            ServerLevel overworld = server.overworld();
            if (overworld != null) {
                RoadNetworkService.onServerTick(overworld);
            }
        });
    }

    /**
     * Chunk-load fallback. The dimension guard mirrors the road service: only the Overworld holds
     * the persisted graph, so other dimensions are skipped before any work is scheduled.
     */
    public static void chunkLoaded(ServerLevel level, ChunkAccess chunk, boolean newChunk) {
        guard("chunk load", () -> {
            if (!Level.OVERWORLD.equals(level.dimension())) {
                return;
            }
            RoadStructureHooks.onChunkLoaded(level, chunk, newChunk);
        });
    }

    public static void chunkUnloaded(ServerLevel level, ChunkAccess chunk) {
        guard("chunk unload", () -> {
            if (!Level.OVERWORLD.equals(level.dimension())) {
                return;
            }
            RoadNetworkService.onChunkUnloaded(level, chunk.getPos().pack());
        });
    }

    public static void structureStarts(ServerLevel level, ChunkAccess chunk) {
        guard("structure discovery", () -> {
            if (!Level.OVERWORLD.equals(level.dimension())) {
                return;
            }
            RoadStructureHooks.onStructureStartsAvailable(level, chunk);
        });
    }

    public static void serverStopping() {
        guard("server stop", RoadNetworkService::onServerStopping);
    }

    private static void guard(String action, Runnable task) {
        try {
            task.run();
        } catch (VirtualMachineError fatal) {
            throw fatal;
        } catch (Throwable failure) {
            DynamicRoads.LOGGER.error("DynamicRoads hook failed during {}", action, failure);
        }
    }
}
