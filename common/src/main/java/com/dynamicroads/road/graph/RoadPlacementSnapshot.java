package com.dynamicroads.road.graph;

import com.dynamicroads.road.town.ProtectedBox;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Immutable, worldgen-thread-safe view of the road graph.
 *
 * <p>The chunk index is rebuilt from each node's own coordinates instead of trusting the caller's
 * keys. Placement iterates {@link #placementNodes(long)}, so a stale or duplicated key would write a
 * node into the wrong chunk; rebuilding keeps placement confined to the chunk it asked for and
 * collapses duplicates that incremental edge inserts can produce.
 */
public final class RoadPlacementSnapshot {
    private static final int REACH = 5;

    public record BridgeRun(long anchorKey, int length, int designLength, int fromStart, int fromEnd,
                            RoadDirection axis, int lateralStep, String biome, int depth, boolean civic,
                            int startGate, int endGate) {
        public boolean openSide(int offset) {
            int sign = Integer.signum(offset);
            return sign != 0 && (fromStart < 2 && startGate == sign || fromEnd < 2 && endGate == sign);
        }

        public int width() {
            return civic ? 6 : 5;
        }
    }

    private final Map<Long, List<RoadNode>> nodesByChunk;
    private final LongSet placementIndex;
    private final Map<Long, RoadDirection> directionsByNode;
    private final Map<Long, BridgeRun> bridgeRunsByNode;
    private final List<ProtectedBox> protectedBoxes;
    private final long revision;
    private final List<BlockPos> centers;

    public RoadPlacementSnapshot(
            Map<Long, List<RoadNode>> nodesByChunk,
            List<ProtectedBox> protectedBoxes,
            long revision
    ) {
        this(nodesByChunk, protectedBoxes, revision, List.of(), List.of());
    }

    public RoadPlacementSnapshot(
            Map<Long, List<RoadNode>> nodesByChunk,
            List<ProtectedBox> protectedBoxes,
            long revision,
            Collection<RoadEdge> edges
    ) {
        this(nodesByChunk, protectedBoxes, revision, edges, List.of());
    }

    public RoadPlacementSnapshot(
            Map<Long, List<RoadNode>> nodesByChunk,
            List<ProtectedBox> protectedBoxes,
            long revision,
            Collection<RoadEdge> edges,
            List<BlockPos> centers
    ) {
        this.centers = centers.stream().map(BlockPos::immutable).toList();
        Map<Long, List<RoadNode>> chunkCopy = new HashMap<>();
        nodesByChunk.values().forEach(value -> {
            for (RoadNode node : value) {
                chunkCopy.computeIfAbsent(node.chunkKey(), ignored -> new ArrayList<>()).add(node);
            }
        });
        List<PlacementEdge> paths = edges == null ? List.of() : edges.stream().map(PlacementEdge::of).toList();
        for (PlacementEdge path : paths) {
            for (RoadNode node : path.infill()) {
                chunkCopy.computeIfAbsent(node.chunkKey(), ignored -> new ArrayList<>()).add(node);
            }
        }
        chunkCopy.replaceAll((key, nodes) -> uniqueByBlock(nodes));
        this.nodesByChunk = Collections.unmodifiableMap(chunkCopy);
        LongSet index = new LongOpenHashSet();
        chunkCopy.values().forEach(nodes -> indexChunks(index, nodes));
        this.placementIndex = LongSets.unmodifiable(index);
        this.protectedBoxes = List.copyOf(protectedBoxes);
        this.directionsByNode = buildDirections(this.nodesByChunk, paths);
        this.bridgeRunsByNode = buildBridgeRuns(paths);
        this.revision = revision;
    }

    private RoadPlacementSnapshot(
            Map<Long, List<RoadNode>> nodesByChunk,
            LongSet placementIndex,
            Map<Long, RoadDirection> directionsByNode,
            Map<Long, BridgeRun> bridgeRunsByNode,
            List<ProtectedBox> protectedBoxes,
            long revision,
            List<BlockPos> centers
    ) {
        this.centers = centers;
        this.nodesByChunk = Collections.unmodifiableMap(nodesByChunk);
        this.placementIndex = LongSets.unmodifiable(placementIndex);
        this.directionsByNode = Collections.unmodifiableMap(directionsByNode);
        this.bridgeRunsByNode = Collections.unmodifiableMap(bridgeRunsByNode);
        this.protectedBoxes = List.copyOf(protectedBoxes);
        this.revision = revision;
    }

    private record PlacementEdge(List<RoadNode> nodes, Set<RoadNode> infill) {
        static PlacementEdge of(RoadEdge edge) {
            List<RoadNode> original = edge.nodes();
            List<RoadNode> dense = null;
            Set<RoadNode> added = new LinkedHashSet<>();
            for (int index = 1; index < original.size(); index++) {
                RoadNode before = original.get(index - 1);
                RoadNode after = original.get(index);
                int dx = after.x() - before.x();
                int dz = after.z() - before.z();
                if (Math.max(Math.abs(dx), Math.abs(dz)) == 2) {
                    if (dense == null) dense = new ArrayList<>(original.subList(0, index));
                    boolean bridge = before.isBridge() && after.isBridge();
                    NodeKind kind = bridge ? NodeKind.BRIDGE
                            : before.kind() == NodeKind.SURFACE && after.kind() == NodeKind.SURFACE
                            ? NodeKind.SURFACE : NodeKind.TOWN_STREET;
                    RoadNode middle = new RoadNode(before.x() + Math.floorDiv(dx, 2),
                            Math.floorDiv(before.y() + after.y(), 2), before.z() + Math.floorDiv(dz, 2), kind);
                    dense.add(middle);
                    added.add(middle);
                }
                if (dense != null) dense.add(after);
            }
            return new PlacementEdge(dense == null ? original : List.copyOf(dense),
                    Collections.unmodifiableSet(added));
        }
    }

    private Map<Long, BridgeRun> buildBridgeRuns(List<PlacementEdge> edges) {
        Map<Long, BridgeRun> result = new HashMap<>();
        for (PlacementEdge edge : edges) {
            addBridgeRuns(result, edge);
        }
        return Collections.unmodifiableMap(result);
    }

    private void addBridgeRuns(Map<Long, BridgeRun> destination, PlacementEdge edge) {
        List<RoadNode> nodes = edge.nodes();
        int index = 0;
        while (index < nodes.size()) {
            if (!nodes.get(index).isBridge()) {
                index++;
                continue;
            }
            int start = index;
            while (index < nodes.size() && nodes.get(index).isBridge()) {
                index++;
            }
            int end = index;
            long anchorKey = nodes.get(start).blockKey();
            int length = end - start;
            RoadNode middle = nodes.get(start + length / 2);
            boolean civic = centers.stream().anyMatch(center -> Math.hypot(
                    center.getX() - middle.x(), center.getZ() - middle.z()) <= 128);
            RoadNode first = nodes.get(length == 1 && start > 0 ? start - 1 : start);
            RoadNode last = nodes.get(length == 1 && end < nodes.size() ? end : end - 1);
            int deltaX = last.x() - first.x();
            int deltaZ = last.z() - first.z();
            RoadDirection axis = deltaX == 0 && deltaZ == 0 ? null : Math.abs(deltaX) >= Math.abs(deltaZ)
                    ? new RoadDirection(Integer.signum(deltaX), 0)
                    : new RoadDirection(0, Integer.signum(deltaZ));
            int startGate = approach(nodes, start, -1, axis);
            int endGate = approach(nodes, end - 1, 1, axis);
            int depth = 0;
            int designLength = length;
            Map<String, Integer> counts = new LinkedHashMap<>();
            String biome = "";
            for (RoadNode sample : nodes.subList(start, end)) {
                if (edge.infill().contains(sample)) designLength--;
                depth = Math.max(depth, sample.clearance());
                String name = sample.biome();
                if (name.isEmpty() || name.contains("river") || name.contains("ocean")) {
                    continue;
                }
                if (counts.merge(name, 1, Integer::sum) > counts.getOrDefault(biome, 0)) {
                    biome = name;
                }
            }
            if (counts.size() > 1 && (biome.contains("desert") || biome.contains("badlands"))) {
                biome = "";
            }
            for (int nodeIndex = start; nodeIndex < end; nodeIndex++) {
                RoadNode node = nodes.get(nodeIndex);
                int fromStart = nodeIndex - start;
                RoadNode previous = nodes.get(Math.max(start, nodeIndex - 1));
                int lateralStep = axis == null ? 0 : axis.dx() * (node.z() - previous.z())
                        - axis.dz() * (node.x() - previous.x());
                destination.putIfAbsent(
                        node.blockKey(),
                        new BridgeRun(anchorKey, length, designLength, fromStart, end - nodeIndex - 1,
                                axis, lateralStep, biome, depth, civic, startGate, endGate)
                );
            }
        }
    }

    private static int approach(List<RoadNode> nodes, int bank, int step, RoadDirection axis) {
        if (axis == null) return 0;
        RoadNode origin = nodes.get(bank);
        int side = 0;
        for (int distance = 1; distance <= 4; distance++) {
            int index = bank + step * distance;
            if (index < 0 || index >= nodes.size() || nodes.get(index).isBridge()) break;
            int dx = nodes.get(index).x() - origin.x();
            int dz = nodes.get(index).z() - origin.z();
            int outward = step * (axis.dx() * dx + axis.dz() * dz);
            int lateral = axis.dx() * dz - axis.dz() * dx;
            if (outward >= 2) break;
            if (Math.abs(lateral) > outward) side = Integer.signum(lateral);
        }
        return side;
    }

    private static Map<Long, RoadDirection> buildDirections(
            Map<Long, List<RoadNode>> nodesByChunk,
            List<PlacementEdge> edges
    ) {
        Map<Long, RoadDirection> result = new HashMap<>();
        for (PlacementEdge edge : edges) {
            addDirections(result, edge);
        }
        if (!result.isEmpty()) {
            return Collections.unmodifiableMap(result);
        }

        List<RoadNode> allNodes = new ArrayList<>();
        nodesByChunk.values().forEach(allNodes::addAll);
        for (RoadNode node : allNodes) {
            int sumX = 0;
            int sumZ = 0;
            for (RoadNode candidate : allNodes) {
                if (candidate.blockKey() == node.blockKey()) {
                    continue;
                }
                int dx = candidate.x() - node.x();
                int dz = candidate.z() - node.z();
                if (Math.max(Math.abs(dx), Math.abs(dz)) <= 2) {
                    sumX += Integer.signum(dx);
                    sumZ += Integer.signum(dz);
                }
            }
            RoadDirection direction = dominant(sumX, sumZ);
            if (direction != null) {
                result.put(node.blockKey(), direction);
            }
        }
        return Collections.unmodifiableMap(result);
    }

    private static RoadNode distinctNeighbor(List<RoadNode> nodes, int index, int step) {
        RoadNode origin = nodes.get(index);
        int cursor = index + step;
        while (cursor >= 0 && cursor < nodes.size()) {
            RoadNode candidate = nodes.get(cursor);
            if (candidate.blockKey() != origin.blockKey()) {
                return candidate;
            }
            cursor += step;
        }
        return null;
    }

    private static RoadDirection directionBetween(
            RoadNode origin,
            RoadNode previous,
            RoadNode next
    ) {
        if (previous == null && next == null) {
            return null;
        }
        int dx;
        int dz;
        if (previous != null && next != null) {
            dx = Integer.signum(next.x() - previous.x());
            dz = Integer.signum(next.z() - previous.z());
        } else if (next != null) {
            dx = Integer.signum(next.x() - origin.x());
            dz = Integer.signum(next.z() - origin.z());
        } else {
            dx = Integer.signum(origin.x() - previous.x());
            dz = Integer.signum(origin.z() - previous.z());
        }
        return dominant(dx, dz);
    }

    private static RoadDirection dominant(int dx, int dz) {
        int absoluteX = Math.abs(dx);
        int absoluteZ = Math.abs(dz);
        if (absoluteX == 0 && absoluteZ == 0) {
            return null;
        }
        if (absoluteX > absoluteZ * 2) {
            return new RoadDirection(Integer.signum(dx), 0);
        }
        if (absoluteZ > absoluteX * 2) {
            return new RoadDirection(0, Integer.signum(dz));
        }
        return new RoadDirection(Integer.signum(dx), Integer.signum(dz));
    }

    private static List<RoadNode> uniqueByBlock(List<RoadNode> nodes) {
        Map<Long, RoadNode> unique = new LinkedHashMap<>();
        for (RoadNode node : nodes) {
            unique.putIfAbsent(node.blockKey(), node);
        }
        return List.copyOf(unique.values());
    }

    public static RoadPlacementSnapshot empty() {
        return new RoadPlacementSnapshot(Map.of(), List.of(), -1L);
    }

    public List<RoadNode> nodesForChunk(long chunkKey) {
        return this.nodesByChunk.getOrDefault(chunkKey, List.of());
    }

    public static Set<Long> placementChunks(RoadEdge edge) {
        return placementChunks(edge.nodes());
    }

    static Set<Long> placementChunks(List<RoadNode> nodes) {
        LongSet chunks = new LongOpenHashSet();
        indexChunks(chunks, nodes);
        return chunks;
    }

    private static void indexChunks(LongSet chunks, List<RoadNode> nodes) {
        for (RoadNode node : nodes) {
            for (int chunkX = (node.x() - REACH) >> 4; chunkX <= (node.x() + REACH) >> 4; chunkX++) {
                for (int chunkZ = (node.z() - REACH) >> 4; chunkZ <= (node.z() + REACH) >> 4; chunkZ++) {
                    chunks.add(ChunkPos.pack(chunkX, chunkZ));
                }
            }
        }
    }

    public boolean hasPlacementNodes(long chunkKey) {
        return placementIndex.contains(chunkKey);
    }

    public List<RoadNode> placementNodes(long chunkKey) {
        if (!hasPlacementNodes(chunkKey)) return List.of();
        ChunkPos chunk = ChunkPos.unpack(chunkKey);
        List<RoadNode> result = new ArrayList<>();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                for (RoadNode node : nodesForChunk(ChunkPos.pack(chunk.x() + dx, chunk.z() + dz))) {
                    if (node.x() >= chunk.getMinBlockX() - REACH && node.x() <= chunk.getMaxBlockX() + REACH
                            && node.z() >= chunk.getMinBlockZ() - REACH && node.z() <= chunk.getMaxBlockZ() + REACH) {
                        result.add(node);
                    }
                }
            }
        }
        return List.copyOf(result);
    }

    public BlockPos nearbyTown(BlockPos pos) {
        return nearestTown(pos, 128);
    }

    public BlockPos nearestTown(BlockPos pos, int radius) {
        BlockPos nearest = null;
        long best = (long) radius * radius;
        for (BlockPos center : centers) {
            long dx = center.getX() - pos.getX();
            long dz = center.getZ() - pos.getZ();
            long distance = dx * dx + dz * dz;
            if (distance < best || distance == best && (nearest == null || center.asLong() < nearest.asLong())) {
                nearest = center;
                best = distance;
            }
        }
        return nearest;
    }

    public RoadNode nodeAt(int x, int z) {
        long blockKey = RoadNode.blockKey(x, z);
        long chunkKey = ChunkPos.pack(Math.floorDiv(x, 16), Math.floorDiv(z, 16));
        for (RoadNode node : this.nodesForChunk(chunkKey)) {
            if (node.blockKey() == blockKey) {
                return node;
            }
        }
        return null;
    }

    public RoadDirection directionAt(int x, int z) {
        return this.directionsByNode.get(RoadNode.blockKey(x, z));
    }

    public BridgeRun bridgeRunAt(int x, int z) {
        return this.bridgeRunsByNode.get(RoadNode.blockKey(x, z));
    }

    public boolean isProtected(int x, int y, int z) {
        return ProtectedBox.blocked(this.protectedBoxes, x, y, z, 0);
    }

    public List<ProtectedBox> protectedBoxes() {
        return this.protectedBoxes;
    }

    public long revision() {
        return this.revision;
    }

    /**
     * Copy-on-write update used after an immutable edge is committed. Only chunks touched by the
     * new edge are copied, avoiding an all-node snapshot rebuild for every completed road.
     */
    public RoadPlacementSnapshot withAddedEdge(RoadEdge edge, long newRevision) {
        PlacementEdge path = PlacementEdge.of(edge);
        List<RoadNode> addedNodes = path.nodes();
        Map<Long, List<RoadNode>> updated = new HashMap<>(this.nodesByChunk);
        Map<Long, List<RoadNode>> additions = new LinkedHashMap<>();
        for (RoadNode node : addedNodes) {
            additions.computeIfAbsent(node.chunkKey(), ignored -> new ArrayList<>()).add(node);
        }
        additions.forEach((chunkKey, nodes) -> {
            List<RoadNode> merged = new ArrayList<>(updated.getOrDefault(chunkKey, List.of()));
            merged.addAll(nodes);
            updated.put(chunkKey, uniqueByBlock(merged));
        });
        Map<Long, RoadDirection> updatedDirections = new HashMap<>(this.directionsByNode);
        addDirections(updatedDirections, path);
        Map<Long, BridgeRun> updatedBridgeRuns = new HashMap<>(this.bridgeRunsByNode);
        addBridgeRuns(updatedBridgeRuns, path);
        LongSet index = new LongOpenHashSet(this.placementIndex);
        indexChunks(index, addedNodes);
        return new RoadPlacementSnapshot(
                updated,
                index,
                updatedDirections,
                updatedBridgeRuns,
                this.protectedBoxes,
                newRevision,
                this.centers
        );
    }

    private static void addDirections(Map<Long, RoadDirection> result, PlacementEdge edge) {
        List<RoadNode> nodes = edge.nodes();
        for (int index = 0; index < nodes.size(); index++) {
            RoadNode node = nodes.get(index);
            RoadNode previous = distinctNeighbor(nodes, index, -1);
            RoadNode next = distinctNeighbor(nodes, index, 1);
            RoadDirection direction = directionBetween(node, previous, next);
            if (direction != null) {
                result.putIfAbsent(node.blockKey(), direction);
            }
        }
    }
}
