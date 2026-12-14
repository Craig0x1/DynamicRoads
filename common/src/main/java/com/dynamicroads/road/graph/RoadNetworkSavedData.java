package com.dynamicroads.road.graph;

import com.dynamicroads.DynamicRoads;
import com.dynamicroads.road.MathUtil;
import com.dynamicroads.road.RoadConfig;
import com.dynamicroads.road.town.ProtectedBox;
import com.dynamicroads.road.town.TownSnapshot;
import com.dynamicroads.road.town.TownStatus;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Persistent Overworld road graph. Town centers and road nodes are persisted independently from
 * chunk data so the network can be queried before a distant chunk is populated.
 */
public final class RoadNetworkSavedData extends SavedData {
    public static final int GEOMETRY_VERSION = 11;
    public static final int ROUTE_VERSION = 10;

    public record PlacedChunk(long chunk, long revision) {
        public static final Codec<PlacedChunk> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.LONG.fieldOf("chunk").forGetter(PlacedChunk::chunk),
                Codec.LONG.fieldOf("revision").forGetter(PlacedChunk::revision)
        ).apply(instance, PlacedChunk::new));
    }

    public static final Codec<RoadNetworkSavedData> CODEC = RecordCodecBuilder.create(instance ->
            instance.group(
                    TownSnapshot.CODEC.listOf().optionalFieldOf("towns", List.of())
                            .forGetter(RoadNetworkSavedData::townList),
                    RoadEdge.CODEC.listOf().optionalFieldOf("edges", List.of())
                            .forGetter(RoadNetworkSavedData::edgeList),
                    Codec.LONG.optionalFieldOf("revision", 0L)
                            .forGetter(RoadNetworkSavedData::revision),
                    PlacedChunk.CODEC.listOf().optionalFieldOf("placed_chunks", List.of())
                            .forGetter(RoadNetworkSavedData::placedChunkList),
                    Codec.INT.optionalFieldOf("road_width", 0)
                            .forGetter(RoadNetworkSavedData::roadWidth),
                    Codec.INT.optionalFieldOf("geometry_version", 0)
                            .forGetter(RoadNetworkSavedData::geometryVersion),
                    Codec.INT.optionalFieldOf("route_version", 0)
                            .forGetter(RoadNetworkSavedData::routeVersion)
            ).apply(instance, RoadNetworkSavedData::new)
    );

    public static final SavedDataType<RoadNetworkSavedData> TYPE = new SavedDataType<>(
            Identifier.fromNamespaceAndPath(DynamicRoads.MOD_ID, "road_network"),
            RoadNetworkSavedData::new,
            CODEC,
            null
    );

    private final Map<Identifier, TownSnapshot> towns = new LinkedHashMap<>();
    private final Map<EdgeKey, RoadEdge> edges = new LinkedHashMap<>();
    private final Map<Long, List<RoadNode>> nodesByChunk = new HashMap<>();
    private final Map<Long, Long> placedChunks = new HashMap<>();
    private long revision;
    private int roadWidth;
    private int geometryVersion;
    private int routeVersion;
    private RoadPlacementSnapshot cachedPlacementSnapshot;
    private long cachedPlacementRevision = Long.MIN_VALUE;

    public RoadNetworkSavedData() {
    }

    public RoadNetworkSavedData(
            List<TownSnapshot> storedTowns,
            List<RoadEdge> storedEdges,
            long storedRevision
    ) {
        this(storedTowns, storedEdges, storedRevision, List.of());
    }

    public RoadNetworkSavedData(
            List<TownSnapshot> storedTowns,
            List<RoadEdge> storedEdges,
            long storedRevision,
            List<PlacedChunk> storedPlacedChunks
    ) {
        this(storedTowns, storedEdges, storedRevision, storedPlacedChunks, 0, 0, 0);
    }

    public RoadNetworkSavedData(
            List<TownSnapshot> storedTowns,
            List<RoadEdge> storedEdges,
            long storedRevision,
            List<PlacedChunk> storedPlacedChunks,
            int storedRoadWidth
    ) {
        this(storedTowns, storedEdges, storedRevision, storedPlacedChunks, storedRoadWidth, 0, 0);
    }

    public RoadNetworkSavedData(
            List<TownSnapshot> storedTowns,
            List<RoadEdge> storedEdges,
            long storedRevision,
            List<PlacedChunk> storedPlacedChunks,
            int storedRoadWidth,
            int storedGeometryVersion
    ) {
        this(
                storedTowns,
                storedEdges,
                storedRevision,
                storedPlacedChunks,
                storedRoadWidth,
                storedGeometryVersion,
                0
        );
    }

    public RoadNetworkSavedData(
            List<TownSnapshot> storedTowns,
            List<RoadEdge> storedEdges,
            long storedRevision,
            List<PlacedChunk> storedPlacedChunks,
            int storedRoadWidth,
            int storedGeometryVersion,
            int storedRouteVersion
    ) {
        for (TownSnapshot town : storedTowns) {
            this.towns.put(town.id(), town);
        }
        for (RoadEdge edge : storedEdges) {
            TownSnapshot first = this.towns.get(edge.fromTown());
            TownSnapshot second = this.towns.get(edge.toTown());
            if (first != null && second != null) {
                this.edges.put(edge.key(), edge);
            }
        }
        this.revision = storedRevision;
        this.roadWidth = storedRoadWidth;
        this.geometryVersion = storedGeometryVersion;
        this.routeVersion = storedRouteVersion;
        for (PlacedChunk placed : storedPlacedChunks) {
            this.placedChunks.put(placed.chunk(), placed.revision());
        }
        this.rebuildChunkIndex();
    }

    public static RoadNetworkSavedData get(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(TYPE);
    }

    public synchronized List<TownSnapshot> townsSnapshot() {
        return this.towns.values().stream()
                .sorted(Comparator.comparing(town -> town.id().toString()))
                .toList();
    }

    public synchronized List<RoadEdge> edgesSnapshot() {
        return this.edges.values().stream()
                .sorted(Comparator.comparing(edge -> edge.key().toString()))
                .toList();
    }

    public synchronized Optional<TownSnapshot> town(Identifier id) {
        return Optional.ofNullable(this.towns.get(id));
    }

    public synchronized int townCount() {
        return this.towns.size();
    }

    public synchronized long revision() {
        return this.revision;
    }

    public synchronized int roadWidth() {
        return this.roadWidth;
    }

    public synchronized int geometryVersion() {
        return this.geometryVersion;
    }

    public synchronized int routeVersion() {
        return this.routeVersion;
    }

    /**
     * Road width is part of the generated geometry contract. A changed brush invalidates prior
     * processed chunks even though the stored centerline is unchanged.
     */
    public synchronized boolean synchronizeRoadWidth(int configuredWidth) {
        return this.synchronizeGeometry(configuredWidth, this.geometryVersion);
    }

    public synchronized boolean synchronizeGeometry(int configuredWidth, int configuredVersion) {
        if (this.roadWidth == configuredWidth && this.geometryVersion == configuredVersion) {
            return false;
        }
        this.roadWidth = configuredWidth;
        this.geometryVersion = configuredVersion;
        this.placedChunks.clear();
        this.cachedPlacementSnapshot = null;
        this.cachedPlacementRevision = Long.MIN_VALUE;
        this.revision++;
        this.setDirty();
        return true;
    }

    public synchronized boolean synchronizeRouteVersion(int configuredVersion) {
        if (this.routeVersion == configuredVersion) {
            return false;
        }
        this.routeVersion = configuredVersion;
        this.edges.clear();
        this.nodesByChunk.clear();
        this.placedChunks.clear();
        this.cachedPlacementSnapshot = null;
        this.cachedPlacementRevision = Long.MIN_VALUE;
        this.revision++;
        this.setDirty();
        return true;
    }

    /**
     * Adds a town and folds a provisional discovery into a nearby confirmed structure start.
     *
     * @return the ID of the newly added town, or empty if no graph change was necessary
     */
    public synchronized Optional<Identifier> addOrUpdateTown(TownSnapshot discovered) {
        Optional<TownSnapshot> nearby = this.findNearbyTown(discovered);
        Identifier id = nearby.map(TownSnapshot::id).orElse(discovered.id());
        TownSnapshot replacement = discovered.withId(id);

        TownSnapshot existing = this.towns.get(id);
        if (existing != null
                && existing.status() == TownStatus.CONFIRMED
                && replacement.status() == TownStatus.PROVISIONAL) {
            return Optional.empty();
        }
        if (existing != null && equivalent(existing, replacement)) {
            return Optional.empty();
        }

        this.towns.put(id, replacement);
        if (existing != null && !preservesCompletedRoads(existing, replacement)) {
            this.edges.entrySet().removeIf(entry -> entry.getKey().first().equals(id)
                    || entry.getKey().second().equals(id));
            this.placedChunks.clear();
            this.rebuildChunkIndex();
        }
        this.cachedPlacementSnapshot = null;
        this.cachedPlacementRevision = Long.MIN_VALUE;
        this.revision++;
        this.setDirty();
        return Optional.of(id);
    }

    public synchronized boolean addEdge(RoadEdge edge) {
        EdgeKey key = edge.key();
        if (edge.nodes().isEmpty() || this.edges.containsKey(key)) {
            return false;
        }
        this.edges.put(key, edge);
        List<RoadNode> additions = new ArrayList<>();
        for (RoadNode node : edge.nodes()) {
            List<RoadNode> chunk = this.nodesByChunk.computeIfAbsent(node.chunkKey(), ignored -> new ArrayList<>());
            if (!chunk.contains(node)) {
                chunk.add(node);
                additions.add(node);
            }
        }
        RoadPlacementSnapshot.placementChunks(additions).forEach(this.placedChunks::remove);
        this.revision++;
        if (this.cachedPlacementSnapshot != null) {
            this.cachedPlacementSnapshot =
                    this.cachedPlacementSnapshot.withAddedEdge(edge, this.revision);
            this.cachedPlacementRevision = this.revision;
        }
        this.setDirty();
        return true;
    }

    public synchronized Set<EdgeKey> edgeKeys() {
        return Set.copyOf(this.edges.keySet());
    }

    /**
     * Computes a deterministic Minimum Spanning Forest. Short edges are preferred, but at least
     * one edge is added between every remaining component even when that component is farther
     * away than {@code maximumTownConnectionBlocks}. The configured limit therefore suppresses
     * long spaghetti edges; it must never disconnect settlements.
     */
    public synchronized Set<EdgeKey> desiredNetworkEdges() {
        return Set.copyOf(this.desiredNetworkEdgesWithType().keySet());
    }

    public synchronized Map<EdgeKey, Boolean> desiredNetworkEdgesWithType() {
        List<TownSnapshot> ordered = this.townsSnapshot();
        if (ordered.size() < 2) {
            return Map.of();
        }

        List<GraphCandidate> candidates = new ArrayList<>();
        for (int first = 0; first < ordered.size(); first++) {
            for (int second = first + 1; second < ordered.size(); second++) {
                candidates.add(new GraphCandidate(
                        first,
                        second,
                        MathUtil.horizontalDistance(
                                ordered.get(first).center(),
                                ordered.get(second).center()
                        )
                ));
            }
        }
        candidates.sort(Comparator
                .comparingInt(GraphCandidate::distance)
                .thenComparingInt(GraphCandidate::first)
                .thenComparingInt(GraphCandidate::second));

        Map<EdgeKey, Boolean> result = new LinkedHashMap<>();
        UnionFind connected = new UnionFind(ordered.size());
        int localLimit = RoadConfig.get().maximumTownConnectionBlocks;

        for (GraphCandidate candidate : candidates) {
            EdgeKey key = EdgeKey.of(ordered.get(candidate.first()).id(), ordered.get(candidate.second()).id());
            RoadEdge existing = this.edges.get(key);
            if (existing != null) {
                connected.union(candidate.first(), candidate.second());
                result.put(key, existing.loop());
            }
        }

        // Prefer a conventional local MST so nearby towns form a clean, low-overlap network.
        for (GraphCandidate candidate : candidates) {
            if (localLimit > 0 && candidate.distance() > localLimit) {
                continue;
            }
            this.addSpanningEdge(candidate, ordered, connected, result);
        }

        // A distance limit is not permission to strand a settlement. Bridge any remaining
        // components by their shortest available edge; oceans are handled during placement.
        for (GraphCandidate candidate : candidates) {
            if (connected.components() == 1) {
                break;
            }
            this.addSpanningEdge(candidate, ordered, connected, result);
        }

        int minimumDegree = Math.min(RoadConfig.get().minimumTownDegree, ordered.size() - 1);
        for (TownSnapshot town : ordered) {
            while (this.degree(town.id(), result.keySet()) < minimumDegree) {
                TownSnapshot nearest = this.nearestUnconnected(town, result.keySet(), ordered);
                if (nearest == null) {
                    break;
                }
                result.put(EdgeKey.of(town.id(), nearest.id()), true);
            }
        }

        return Map.copyOf(result);
    }

    public synchronized RoadPlacementSnapshot placementSnapshot() {
        if (this.cachedPlacementSnapshot != null
                && this.cachedPlacementRevision == this.revision) {
            return this.cachedPlacementSnapshot;
        }
        List<ProtectedBox> boxes = this.towns.values().stream()
                .flatMap(town -> town.buildings().stream())
                .toList();
        this.cachedPlacementSnapshot =
                new RoadPlacementSnapshot(
                        this.nodesByChunk,
                        boxes,
                        this.revision,
                        this.edges.values(),
                        this.towns.values().stream().map(TownSnapshot::center).toList()
                );
        this.cachedPlacementRevision = this.revision;
        return this.cachedPlacementSnapshot;
    }

    public synchronized Set<Long> occupiedReuseCells(int cellSize) {
        int step = Math.max(1, cellSize);
        Set<Long> cells = new HashSet<>();
        for (List<RoadNode> nodes : this.nodesByChunk.values()) {
            for (RoadNode node : nodes) {
                cells.add(reuseCell(node.x(), node.z(), step));
            }
        }
        return Set.copyOf(cells);
    }

    public static long reuseCell(int x, int z, int step) {
        return RoadNode.blockKey(Math.floorDiv(x, step), Math.floorDiv(z, step));
    }

    public synchronized List<RoadNode> nodesForChunk(long chunkKey) {
        return List.copyOf(this.nodesByChunk.getOrDefault(chunkKey, List.of()));
    }

    public synchronized boolean chunkProcessed(long chunkKey) {
        return this.placedChunks.containsKey(chunkKey);
    }

    public synchronized void markChunkProcessed(long chunkKey, long revision) {
        Long previous = this.placedChunks.put(chunkKey, revision);
        if (previous == null || previous != revision) {
            this.setDirty();
        }
    }

    private List<TownSnapshot> townList() {
        return this.townsSnapshot();
    }

    private List<RoadEdge> edgeList() {
        return List.copyOf(this.edges.values());
    }

    private List<PlacedChunk> placedChunkList() {
        return this.placedChunks.entrySet().stream()
                .map(entry -> new PlacedChunk(entry.getKey(), entry.getValue()))
                .toList();
    }

    private Optional<TownSnapshot> findNearbyTown(TownSnapshot discovered) {
        int mergeDistance = Math.max(64, Math.min(160, Math.max(discovered.width(), discovered.depth())));
        return this.towns.values().stream()
                .filter(town -> town.structureId().equals(discovered.structureId()))
                .filter(town -> MathUtil.horizontalDistance(town.center(), discovered.center()) <= mergeDistance)
                .min(Comparator.comparingInt(town -> MathUtil.horizontalDistance(
                        town.center(),
                        discovered.center()
                )));
    }

    private int degree(Identifier town, Set<EdgeKey> candidates) {
        int degree = 0;
        for (EdgeKey edge : candidates) {
            if (edge.first().equals(town) || edge.second().equals(town)) {
                degree++;
            }
        }
        return degree;
    }

    private void addSpanningEdge(
            GraphCandidate candidate,
            List<TownSnapshot> ordered,
            UnionFind connected,
            Map<EdgeKey, Boolean> result
    ) {
        if (!connected.union(candidate.first(), candidate.second())) {
            return;
        }
        result.put(
                EdgeKey.of(
                        ordered.get(candidate.first()).id(),
                        ordered.get(candidate.second()).id()
                ),
                false
        );
    }

    private TownSnapshot nearestUnconnected(
            TownSnapshot town,
            Set<EdgeKey> candidates,
            List<TownSnapshot> allTowns
    ) {
        TownSnapshot nearest = null;
        int nearestDistance = Integer.MAX_VALUE;
        for (TownSnapshot candidate : allTowns) {
            if (candidate.id().equals(town.id())
                    || candidates.contains(EdgeKey.of(town.id(), candidate.id()))) {
                continue;
            }
            int distance = MathUtil.horizontalDistance(town.center(), candidate.center());
            if (distance > RoadConfig.get().maximumTownConnectionBlocks) {
                continue;
            }
            if (distance < nearestDistance) {
                nearest = candidate;
                nearestDistance = distance;
            }
        }
        return nearest;
    }

    private void rebuildChunkIndex() {
        this.nodesByChunk.clear();
        for (RoadEdge edge : this.edges.values()) {
            for (RoadNode node : edge.nodes()) {
                this.nodesByChunk.computeIfAbsent(node.chunkKey(), ignored -> new ArrayList<>()).add(node);
            }
        }
        this.nodesByChunk.replaceAll((ignored, nodes) -> {
            Map<Long, RoadNode> unique = new LinkedHashMap<>();
            nodes.stream()
                    .sorted(Comparator.comparingLong(RoadNode::blockKey))
                    .forEach(node -> unique.putIfAbsent(node.blockKey(), node));
            return new ArrayList<>(unique.values());
        });
    }

    private static boolean equivalent(TownSnapshot first, TownSnapshot second) {
        return first.center().equals(second.center())
                && first.minX() == second.minX()
                && first.minZ() == second.minZ()
                && first.maxX() == second.maxX()
                && first.maxZ() == second.maxZ()
                && first.status() == second.status()
                && first.buildings().equals(second.buildings());
    }

    /**
     * Mathematical town prediction is intentionally followed by exact structure-start discovery.
     * A small center/bounds refinement identifies the same settlement and must retain roads that
     * are already on disk; replacing them would generate a second nearby trail while the first
     * trail's blocks remain in the world.
     */
    private static boolean preservesCompletedRoads(
            TownSnapshot existing,
            TownSnapshot replacement
    ) {
        return MathUtil.horizontalDistance(existing.center(), replacement.center()) <= 32;
    }

    private record GraphCandidate(int first, int second, int distance) {
    }

    private static final class UnionFind {
        private final int[] parents;
        private final byte[] ranks;
        private int components;

        private UnionFind(int size) {
            this.parents = new int[size];
            this.ranks = new byte[size];
            this.components = size;
            for (int index = 0; index < size; index++) {
                this.parents[index] = index;
            }
        }

        private int find(int value) {
            int root = value;
            while (this.parents[root] != root) {
                root = this.parents[root];
            }
            while (this.parents[value] != value) {
                int parent = this.parents[value];
                this.parents[value] = root;
                value = parent;
            }
            return root;
        }

        private boolean union(int first, int second) {
            int firstRoot = this.find(first);
            int secondRoot = this.find(second);
            if (firstRoot == secondRoot) {
                return false;
            }
            if (this.ranks[firstRoot] < this.ranks[secondRoot]) {
                this.parents[firstRoot] = secondRoot;
            } else if (this.ranks[firstRoot] > this.ranks[secondRoot]) {
                this.parents[secondRoot] = firstRoot;
            } else {
                this.parents[secondRoot] = firstRoot;
                this.ranks[firstRoot]++;
            }
            this.components--;
            return true;
        }

        private int components() {
            return this.components;
        }
    }
}
