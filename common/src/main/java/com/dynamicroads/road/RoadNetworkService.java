package com.dynamicroads.road;

import com.dynamicroads.DynamicRoads;
import com.dynamicroads.encounter.RoadEncounters;
import com.dynamicroads.road.graph.EdgeKey;
import com.dynamicroads.road.graph.RoadEdge;
import com.dynamicroads.road.graph.RoadNetworkSavedData;
import com.dynamicroads.road.graph.RoadPlacementSnapshot;
import com.dynamicroads.road.path.RoadPathPlanner;
import com.dynamicroads.road.path.TerrainSampler;
import com.dynamicroads.road.town.TownDiscovery;
import com.dynamicroads.road.town.TownSnapshot;
import com.dynamicroads.road.worldgen.RoadBlockPlacer;
import com.dynamicroads.road.worldgen.RoadVegetation;
import com.dynamicroads.road.worldgen.RoadWorldgenCache;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.structure.StructureStart;

import java.nio.file.Path;
import java.util.Comparator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Main-thread coordinator around the persisted graph, asynchronous planners, and read-only
 * worldgen cache.
 */
public final class RoadNetworkService {
    private static final ExecutorService PATH_EXECUTOR = Executors.newFixedThreadPool(
            Math.max(1, Math.min(2, Runtime.getRuntime().availableProcessors() - 1)),
            runnable -> {
                Thread thread = new Thread(runnable, "dynamicroads-road-planner");
                thread.setDaemon(true);
                thread.setPriority(Thread.MIN_PRIORITY);
                return thread;
            }
    );
    private static final Map<ResourceKey<Level>, Set<EdgeKey>> IN_FLIGHT = new ConcurrentHashMap<>();
    private static final Map<ResourceKey<Level>, Map<EdgeKey, Long>> RETRY_AFTER = new ConcurrentHashMap<>();
    private static final Map<ResourceKey<Level>, Long> NEXT_DISCOVERY = new ConcurrentHashMap<>();
    private static final Map<ResourceKey<Level>, Long> NEXT_PLACEMENT_SCAN =
            new ConcurrentHashMap<>();
    private static final Map<ResourceKey<Level>, Long> LAST_CACHE_REVISION = new ConcurrentHashMap<>();
    private static final Map<ResourceKey<Level>, Set<Long>> NEW_CHUNKS = new ConcurrentHashMap<>();
    private static final Map<ResourceKey<Level>, Set<Long>> PENDING_PLACEMENTS =
            new ConcurrentHashMap<>();
    private static final Map<ResourceKey<Level>, Integer> PREDICTION_CURSOR = new ConcurrentHashMap<>();
    private static final Map<ResourceKey<Level>, AtomicBoolean> PREDICTION_IN_FLIGHT =
            new ConcurrentHashMap<>();
    private static final Map<ResourceKey<Level>, AtomicLong> ZERO_PLACEMENT_REPORTS =
            new ConcurrentHashMap<>();
    private static final AtomicLong SERVER_EPOCH = new AtomicLong();
    private static final Map<UUID, ChunkPos> LAST_PREDICTION = new ConcurrentHashMap<>();
    private static final ExecutorService DISCOVERY_EXECUTOR = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("dynamicroads-town-discovery").factory());
    private RoadNetworkService() {
    }

    public static void configure(Path configDirectory) {
        RoadConfig.load(configDirectory);
    }

    public static void onServerStarted(ServerLevel level) {
        SERVER_EPOCH.incrementAndGet();
        if (!RoadConfig.get().enabled) return;
        ServerLevel overworld = overworld(level);
        RoadNetworkSavedData data = RoadNetworkSavedData.get(overworld);
        data.synchronizeGeometry(
                RoadConfig.get().roadWidth,
                RoadNetworkSavedData.GEOMETRY_VERSION
        );
        data.synchronizeRouteVersion(RoadNetworkSavedData.ROUTE_VERSION);
        refreshWorldgenCache(overworld, data);
        planNetwork(overworld);
    }

    public static void onServerTick(ServerLevel level) {
        if (!RoadConfig.get().enabled) {
            return;
        }
        ServerLevel overworld = overworld(level);
        RoadNetworkSavedData data = RoadNetworkSavedData.get(overworld);
        ResourceKey<Level> dimension = overworld.dimension();
        long tick = overworld.getGameTime();
        if (tick >= NEXT_PLACEMENT_SCAN.getOrDefault(dimension, 0L)) {
            NEXT_PLACEMENT_SCAN.put(dimension, tick + 20L);
            queueLoadedRoadChunksNearPlayers(overworld, data);
        }
        drainPlacementQueue(overworld, data, 4);
        RoadEncounters.tick(overworld);
        for (ServerPlayer player : overworld.players()) {
            if (needsPrediction(LAST_PREDICTION.get(player.getUUID()), player.chunkPosition(),
                    RoadConfig.get().predictionRadiusChunks)) {
                scheduleTownPrediction(overworld, player);
                break;
            }
        }
        if (tick < NEXT_DISCOVERY.getOrDefault(dimension, 0L)) {
            return;
        }
        NEXT_DISCOVERY.put(dimension, tick + RoadConfig.get().discoveryIntervalTicks);

        if (LAST_CACHE_REVISION.getOrDefault(dimension, Long.MIN_VALUE) != data.revision()) {
            refreshWorldgenCache(overworld, data);
        }
        scheduleTownPrediction(overworld, null);
        // Also retries failed paths after their cooldown, even if discovery finds nothing new.
        planNetwork(overworld);
    }

    public static void onStructureStart(ServerLevel level, StructureStart start) {
        if (!RoadConfig.get().enabled || !level.dimension().equals(Level.OVERWORLD)) return;
        ServerLevel overworld = overworld(level);
        TownDiscovery.fromStructureStart(overworld, start).ifPresent(town -> {
            RoadNetworkSavedData data = RoadNetworkSavedData.get(overworld);
            data.addOrUpdateTown(town).ifPresent(id -> {
                var retries = RETRY_AFTER.get(overworld.dimension());
                if (retries != null) {
                    retries.keySet().removeIf(key -> key.first().equals(id) || key.second().equals(id));
                }
                refreshWorldgenCache(overworld, data);
                planNetwork(overworld);
            });
        });
    }

    public static void onChunkLoaded(ServerLevel level, long chunkKey, boolean newChunk) {
        if (!RoadConfig.get().enabled) return;
        ServerLevel overworld = overworld(level);
        if (!level.dimension().equals(Level.OVERWORLD)) {
            return;
        }
        if (RoadVegetation.pending(chunkKey)) queuePlacement(overworld, chunkKey);
        if (newChunk) {
            NEW_CHUNKS.computeIfAbsent(overworld.dimension(), ignored -> ConcurrentHashMap.newKeySet())
                    .add(chunkKey);
        }
        if (!newChunk && !RoadConfig.get().retrofitLoadedChunks
                && !RoadConfig.get().guaranteeTownConnections) {
            return;
        }
        // Fabric/NeoForge chunk-load callbacks can run before the full chunk is installed.
        // Touching getHeight/getBlockState here recursively waits on that same chunk.
        if (RoadWorldgenCache.get(overworld.dimension()).hasPlacementNodes(chunkKey)) {
            queuePlacement(overworld, chunkKey);
        }
    }

    public static void onChunkUnloaded(ServerLevel level, long chunkKey) {
        ServerLevel overworld = overworld(level);
        Set<Long> chunks = NEW_CHUNKS.get(overworld.dimension());
        if (chunks != null) {
            chunks.remove(chunkKey);
        }
        Set<Long> placements = PENDING_PLACEMENTS.get(overworld.dimension());
        if (placements != null) {
            placements.remove(chunkKey);
        }
    }

    public static void onServerStopping() {
        SERVER_EPOCH.incrementAndGet();
        IN_FLIGHT.clear();
        RETRY_AFTER.clear();
        NEXT_DISCOVERY.clear();
        NEXT_PLACEMENT_SCAN.clear();
        LAST_CACHE_REVISION.clear();
        NEW_CHUNKS.clear();
        PENDING_PLACEMENTS.clear();
        RoadVegetation.reset();
        PREDICTION_CURSOR.clear();
        LAST_PREDICTION.clear();
        PREDICTION_IN_FLIGHT.clear();
        ZERO_PLACEMENT_REPORTS.clear();
        RoadWorldgenCache.clear();
        RoadEncounters.clear();
    }

    public static int inFlight(ServerLevel level) {
        Set<EdgeKey> edges = IN_FLIGHT.get(level.dimension());
        return edges == null ? 0 : edges.size();
    }

    private static void planNetwork(ServerLevel overworld) {
        if (!RoadConfig.get().enabled) return;
        RoadNetworkSavedData data = RoadNetworkSavedData.get(overworld);
        Map<EdgeKey, Boolean> desired = data.desiredNetworkEdgesWithType();
        Set<EdgeKey> existing = data.edgeKeys();
        ResourceKey<Level> dimension = overworld.dimension();
        long tick = overworld.getGameTime();
        long cooldown = RoadConfig.get().pathRetryTicks;
        Set<EdgeKey> inFlight = IN_FLIGHT.computeIfAbsent(dimension, ignored -> ConcurrentHashMap.newKeySet());
        Map<EdgeKey, Long> retryAfter = RETRY_AFTER.computeIfAbsent(
                dimension,
                ignored -> new ConcurrentHashMap<>()
        );
        int maximumJobs = RoadConfig.get().maxConcurrentPathJobs;

        if (inFlight.size() >= maximumJobs) return;
        var pending = desired.entrySet().stream()
                .filter(entry -> !existing.contains(entry.getKey()) && !inFlight.contains(entry.getKey()))
                .filter(entry -> retryAfter.getOrDefault(entry.getKey(), 0L) <= tick)
                .sorted(Comparator.<Map.Entry<EdgeKey, Boolean>>comparingLong(entry ->
                        retryAfter.getOrDefault(entry.getKey(), 0L))
                        .thenComparingDouble(entry -> routePriority(overworld, data, entry.getKey())))
                .toList();
        for (Map.Entry<EdgeKey, Boolean> desiredEdge : pending) {
            if (inFlight.size() >= maximumJobs) {
                break;
            }
            EdgeKey key = desiredEdge.getKey();
            boolean townBusy = inFlight.stream().anyMatch(active ->
                    active.first().equals(key.first())
                            || active.second().equals(key.first())
                            || active.first().equals(key.second())
                            || active.second().equals(key.second())
            );
            if (townBusy) {
                // Plan routes sharing a town sequentially. The next route then sees the first
                // route's occupied exit cells and chooses a separate village gate.
                continue;
            }

            TownSnapshot first = data.town(key.first()).orElse(null);
            TownSnapshot second = data.town(key.second()).orElse(null);
            if (first == null || second == null) {
                continue;
            }
            int localRange = RoadConfig.get().terrainRouteMaximumDistanceBlocks;
            if (localRange > 0 && MathUtil.horizontalDistance(first.center(), second.center()) > localRange
                    && (overworld.players().isEmpty() || predictionPending(overworld))) continue;

            inFlight.add(key);
            TerrainSampler terrain = TerrainSampler.capture(overworld);
            Set<Long> reuseCells = data.occupiedReuseCells(RoadConfig.get().macroStepBlocks);
            var roads = data.edgesSnapshot();
            long seed = overworld.getSeed() ^ ((long) key.hashCode() << 17);
            long epoch = SERVER_EPOCH.get();
            long started = System.nanoTime();
            CompletableFuture
                    .supplyAsync(
                            () -> RoadPathPlanner.shareApproaches(RoadPathPlanner.plan(
                                    seed,
                                    first,
                                    second,
                                    terrain,
                                    reuseCells,
                                    desiredEdge.getValue()
                            ), roads),
                            PATH_EXECUTOR
                    )
                    .whenComplete((edge, failure) -> overworld.getServer().execute(() -> {
                        if (SERVER_EPOCH.get() != epoch) return;
                        inFlight.remove(key);
                        RoadNetworkSavedData current = RoadNetworkSavedData.get(overworld);
                        if (!current.town(key.first()).filter(first::equals).isPresent()
                                || !current.town(key.second()).filter(second::equals).isPresent()
                                || !current.desiredNetworkEdges().contains(key)) {
                            planNetwork(overworld);
                            return;
                        }
                        if (failure != null || edge == null) {
                            if (failure != null) {
                                DynamicRoads.LOGGER.error("Failed to plan road {} -> {}",
                                        key.first(), key.second(), failure);
                            } else {
                                DynamicRoads.LOGGER.debug("No safe road found {} -> {} in {} ms; will retry",
                                        key.first(), key.second(), (System.nanoTime() - started) / 1_000_000);
                            }
                            retryAfter.put(key, overworld.getGameTime() + cooldown);
                            planNetwork(overworld);
                            return;
                        }
                        retryAfter.remove(key);
                        if (current.addEdge(edge)) {
                            DynamicRoads.LOGGER.info(
                                    "Planned road from {} to {} with {} nodes in {} ms",
                                    key.first(),
                                    key.second(),
                                    edge.nodes().size(), (System.nanoTime() - started) / 1_000_000
                            );
                            refreshWorldgenCache(overworld, current);
                            if (RoadConfig.get().guaranteeTownConnections) {
                                queueLoadedEdgeChunks(overworld, edge);
                            }
                            queuePendingGeneratedChunks(overworld);
                            planNetwork(overworld);
                        }
                    }));
        }
    }

    private static double routePriority(ServerLevel level, RoadNetworkSavedData data, EdgeKey key) {
        BlockPos first = data.town(key.first()).orElseThrow().center();
        BlockPos second = data.town(key.second()).orElseThrow().center();
        double nearest = Double.POSITIVE_INFINITY;
        for (ServerPlayer player : level.players()) {
            nearest = Math.min(nearest, Math.min(MathUtil.horizontalDistance(first, player.blockPosition()),
                    MathUtil.horizontalDistance(second, player.blockPosition())));
        }
        return MathUtil.horizontalDistance(first, second) + (Double.isFinite(nearest) ? nearest : 0);
    }

    private static void refreshWorldgenCache(ServerLevel overworld, RoadNetworkSavedData data) {
        RoadWorldgenCache.put(overworld.dimension(), data.placementSnapshot());
        LAST_CACHE_REVISION.put(overworld.dimension(), data.revision());
    }

    static boolean needsPrediction(ChunkPos last, ChunkPos current, int radius) {
        return last == null || Math.max(Math.abs(last.x() - current.x()),
                Math.abs(last.z() - current.z())) >= radius / 4;
    }

    private static boolean predictionPending(ServerLevel level) {
        AtomicBoolean running = PREDICTION_IN_FLIGHT.get(level.dimension());
        if (running != null && running.get()) return true;
        return level.players().stream().anyMatch(player -> needsPrediction(
                LAST_PREDICTION.get(player.getUUID()), player.chunkPosition(), RoadConfig.get().predictionRadiusChunks));
    }

    private static void scheduleTownPrediction(ServerLevel overworld, ServerPlayer moved) {
        AtomicBoolean inFlight = PREDICTION_IN_FLIGHT.computeIfAbsent(
                overworld.dimension(),
                ignored -> new AtomicBoolean()
        );
        if (!inFlight.compareAndSet(false, true)) {
            return;
        }
        var players = overworld.players();
        ServerPlayer player = moved;
        ChunkPos origin;
        if (moved != null) {
            origin = moved.chunkPosition();
        } else if (players.isEmpty()) {
            BlockPos spawn = overworld.getRespawnData().pos();
            origin = new ChunkPos(
                    Math.floorDiv(spawn.getX(), 16),
                    Math.floorDiv(spawn.getZ(), 16)
            );
        } else {
            int cursor = Math.floorMod(
                    PREDICTION_CURSOR.getOrDefault(overworld.dimension(), 0),
                    players.size()
            );
            PREDICTION_CURSOR.put(overworld.dimension(), cursor + 1);
            player = players.get(cursor);
            origin = player.chunkPosition();
        }
        int predictionRadius = RoadConfig.get().predictionRadiusChunks;
        if (player != null) LAST_PREDICTION.put(player.getUUID(), origin);
        int confirmedRadiusBlocks = RoadConfig.get().discoveryRadiusChunks * 16;
        BlockPos originPos = player == null ? overworld.getRespawnData().pos() : player.blockPosition();
        long epoch = SERVER_EPOCH.get();
        TerrainSampler terrain = TerrainSampler.capture(overworld);
        CompletableFuture.supplyAsync(
                () -> TownDiscovery.predictNearby(overworld, origin, predictionRadius, terrain),
                DISCOVERY_EXECUTOR
        ).whenComplete((predictions, failure) -> overworld.getServer().execute(() -> {
            inFlight.set(false);
            if (SERVER_EPOCH.get() != epoch) {
                return;
            }
            if (failure != null) {
                DynamicRoads.LOGGER.error("Failed to predict village candidates", failure);
                return;
            }
            RoadNetworkSavedData data = RoadNetworkSavedData.get(overworld);
            boolean changed = false;
            for (TownSnapshot town : predictions) {
                if (MathUtil.horizontalDistance(town.center(), originPos) <= confirmedRadiusBlocks) {
                    changed |= data.addOrUpdateTown(town).isPresent();
                }
            }
            if (changed) {
                DynamicRoads.LOGGER.info(
                        "Updated road graph with {} of {} predicted town candidates",
                        predictions.size(),
                        data.townCount()
                );
                refreshWorldgenCache(overworld, data);
            }
            planNetwork(overworld);
        }));
    }

    private static void queuePendingGeneratedChunks(ServerLevel overworld) {
        Set<Long> chunks = NEW_CHUNKS.get(overworld.dimension());
        if (chunks == null || chunks.isEmpty()) {
            return;
        }
        for (long chunkKey : Set.copyOf(chunks)) {
            chunks.remove(chunkKey);
            if (!RoadWorldgenCache.get(overworld.dimension()).hasPlacementNodes(chunkKey)) continue;
            ChunkPos chunk = ChunkPos.unpack(chunkKey);
            if (overworld.getChunkSource().getChunkNow(chunk.x(), chunk.z()) != null) {
                queuePlacement(overworld, chunkKey);
            }
        }
    }

    private static void queueLoadedEdgeChunks(ServerLevel overworld, RoadEdge edge) {
        for (long chunkKey : RoadPlacementSnapshot.placementChunks(edge)) {
            ChunkPos chunk = ChunkPos.unpack(chunkKey);
            if (overworld.getChunkSource().getChunkNow(chunk.x(), chunk.z()) != null) {
                queuePlacement(overworld, chunkKey);
            }
        }
    }

    private static void placeChunkIfNeeded(
            ServerLevel overworld,
            long chunkKey,
            RoadNetworkSavedData data
    ) {
        ChunkPos chunk = ChunkPos.unpack(chunkKey);
        if (overworld.getChunkSource().getChunkNow(chunk.x(), chunk.z()) == null) {
            return;
        }
        long revision = data.revision();
        if (data.chunkProcessed(chunkKey)) {
            return;
        }
        var snapshot = data.placementSnapshot();
        if (!snapshot.hasPlacementNodes(chunkKey)) {
            return;
        }
        int placed = RoadBlockPlacer.placeChunkTerrainAware(overworld, chunkKey, snapshot);
        if (placed > 0 || snapshot.nodesForChunk(chunkKey).isEmpty()) {
            data.markChunkProcessed(chunkKey, revision);
            return;
        }
        long report = ZERO_PLACEMENT_REPORTS.computeIfAbsent(
                overworld.dimension(),
                ignored -> new AtomicLong()
        ).incrementAndGet();
        if (report <= 8L) {
            DynamicRoads.LOGGER.warn(
                    "Road placement wrote zero blocks in chunk {} despite {} road nodes",
                    ChunkPos.unpack(chunkKey),
                    snapshot.placementNodes(chunkKey).size()
            );
        }
    }

    public static void queuePlacement(ServerLevel overworld, long chunkKey) {
        PENDING_PLACEMENTS.computeIfAbsent(
                overworld.dimension(),
                ignored -> ConcurrentHashMap.newKeySet()
        ).add(chunkKey);
    }

    private static void queueLoadedRoadChunksNearPlayers(
            ServerLevel overworld,
            RoadNetworkSavedData data
    ) {
        if (data.revision() < 0L || overworld.players().isEmpty()) {
            return;
        }
        var snapshot = data.placementSnapshot();
        int radius = 8;
        for (ServerPlayer player : overworld.players()) {
            ChunkPos center = player.chunkPosition();
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    int chunkX = center.x() + dx;
                    int chunkZ = center.z() + dz;
                    long chunkKey = ChunkPos.pack(chunkX, chunkZ);
                    if (data.chunkProcessed(chunkKey)
                            || !snapshot.hasPlacementNodes(chunkKey)
                            || overworld.getChunkSource().getChunkNow(chunkX, chunkZ) == null) {
                        continue;
                    }
                    queuePlacement(overworld, chunkKey);
                }
            }
        }
    }

    private static void drainPlacementQueue(
            ServerLevel overworld,
            RoadNetworkSavedData data,
            int maximumChunks
    ) {
        Set<Long> pending = PENDING_PLACEMENTS.get(overworld.dimension());
        if (pending == null || pending.isEmpty() || data.revision() < 0L) {
            return;
        }
        var nearby = pending.stream().sorted(Comparator.comparingLong((Long key) -> {
            ChunkPos target = ChunkPos.unpack(key);
            long nearest = Long.MAX_VALUE;
            for (ServerPlayer player : overworld.players()) {
                ChunkPos origin = player.chunkPosition();
                long dx = origin.x() - target.x();
                long dz = origin.z() - target.z();
                nearest = Math.min(nearest, dx * dx + dz * dz);
            }
            return nearest;
        }).thenComparingLong(Long::longValue)).limit(maximumChunks).toList();
        for (long chunkKey : nearby) {
            pending.remove(chunkKey);
            ChunkPos chunk = ChunkPos.unpack(chunkKey);
            if (overworld.getChunkSource().getChunkNow(chunk.x(), chunk.z()) == null) {
                continue;
            }
            if (RoadVegetation.pending(chunkKey)) RoadVegetation.resume(overworld, chunkKey, data.placementSnapshot());
            placeChunkIfNeeded(overworld, chunkKey, data);
        }
    }

    private static ServerLevel overworld(ServerLevel level) {
        ServerLevel overworld = level.getServer().overworld();
        return overworld == null ? level : overworld;
    }
}
