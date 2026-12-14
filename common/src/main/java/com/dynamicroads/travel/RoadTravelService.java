package com.dynamicroads.travel;

import com.dynamicroads.road.graph.RoadNetworkSavedData;
import com.dynamicroads.road.graph.RoadNode;
import com.dynamicroads.road.graph.RoadPlacementSnapshot;
import com.dynamicroads.road.worldgen.RoadPalette;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Main-thread access to proven, loaded portions of the persisted road graph.
 */
public final class RoadTravelService {
    private static final int WAYPOINT_SPACING = 4;
    private static final int MAX_ROUTE_STEPS = 64;

    private RoadTravelService() {
    }

    public static List<BlockPos> findRoute(
            ServerLevel level,
            BlockPos origin,
            int minimumDistance,
            int maximumDistance
    ) {
        RoadPlacementSnapshot snapshot = RoadNetworkSavedData.get(level).placementSnapshot();
        int chunkRadius = Math.floorDiv(maximumDistance, 16) + 2;
        int originChunkX = Math.floorDiv(origin.getX(), 16);
        int originChunkZ = Math.floorDiv(origin.getZ(), 16);
        List<RoadNode> candidates = new ArrayList<>();
        Set<Long> known = new HashSet<>();

        for (int dx = -chunkRadius; dx <= chunkRadius; dx++) {
            for (int dz = -chunkRadius; dz <= chunkRadius; dz++) {
                long chunkKey = ChunkPos.pack(originChunkX + dx, originChunkZ + dz);
                for (RoadNode node : snapshot.nodesForChunk(chunkKey)) {
                    long key = node.blockKey();
                    int distanceSquared = horizontalDistanceSquared(origin, node.x(), node.z());
                    if (distanceSquared < minimumDistance * minimumDistance
                            || distanceSquared > maximumDistance * maximumDistance
                            || !known.add(key)
                            || !isBuilt(level, node)) {
                        continue;
                    }
                    candidates.add(node);
                }
            }
        }
        if (candidates.isEmpty()) {
            return List.of();
        }

        RoadNode start = candidates.stream()
                .min(Comparator.<RoadNode>comparingInt(node ->
                                horizontalDistanceSquared(origin, node.x(), node.z()))
                        .thenComparingLong(RoadNode::blockKey))
                .orElseThrow();
        return buildForwardRoute(level, snapshot, origin, start);
    }

    private static List<BlockPos> buildForwardRoute(
            ServerLevel level,
            RoadPlacementSnapshot snapshot,
            BlockPos origin,
            RoadNode start
    ) {
        int directionX = Integer.signum(start.x() - origin.getX());
        int directionZ = Integer.signum(start.z() - origin.getZ());
        if (directionX == 0 && directionZ == 0) {
            directionX = 1;
        }

        List<BlockPos> waypoints = new ArrayList<>();
        waypoints.add(foot(start));
        Set<Long> visited = new HashSet<>();
        visited.add(start.blockKey());
        RoadNode current = start;
        RoadNode previous = null;

        for (int step = 0; step < MAX_ROUTE_STEPS; step++) {
            RoadNode next = nextNode(snapshot, level, current, previous, directionX, directionZ, visited);
            if (next == null) {
                break;
            }
            previous = current;
            current = next;
            visited.add(current.blockKey());
            if (horizontalDistanceSquared(foot(current), waypoints.getLast().getX(), waypoints.getLast().getZ())
                    >= WAYPOINT_SPACING * WAYPOINT_SPACING) {
                waypoints.add(foot(current));
            }
        }

        BlockPos last = foot(current);
        if (!waypoints.getLast().equals(last)) {
            waypoints.add(last);
        }
        return waypoints.size() >= 2 ? List.copyOf(waypoints) : List.of();
    }

    private static RoadNode nextNode(
            RoadPlacementSnapshot snapshot,
            ServerLevel level,
            RoadNode current,
            RoadNode previous,
            int directionX,
            int directionZ,
            Set<Long> visited
    ) {
        RoadNode best = null;
        int bestScore = Integer.MIN_VALUE;
        for (int[] offset : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
            RoadNode candidate = snapshot.nodeAt(current.x() + offset[0], current.z() + offset[1]);
            if (candidate == null || visited.contains(candidate.blockKey())
                    || previous != null && candidate.blockKey() == previous.blockKey()
                    || !isBuilt(level, candidate)) {
                continue;
            }
            int score = (candidate.x() - current.x()) * directionX
                    + (candidate.z() - current.z()) * directionZ;
            if (score > bestScore || score == bestScore && best != null
                    && candidate.blockKey() < best.blockKey()) {
                best = candidate;
                bestScore = score;
            }
        }
        return best;
    }

    private static boolean isBuilt(ServerLevel level, RoadNode node) {
        ChunkPos chunkPos = node.chunkPos();
        LevelChunk chunk = level.getChunkSource().getChunkNow(chunkPos.x(), chunkPos.z());
        if (chunk == null || level.isOutsideBuildHeight(node.pos())) {
            return false;
        }
        BlockState state = chunk.getBlockState(node.pos());
        return RoadPalette.isExistingStreet(state)
                && level.getWorldBorder().isWithinBounds(node.pos())
                && chunk.getBlockState(node.pos().above()).isAir()
                && chunk.getBlockState(node.pos().above(2)).isAir();
    }

    private static BlockPos foot(RoadNode node) {
        return node.pos().above();
    }

    private static int horizontalDistanceSquared(BlockPos first, int x, int z) {
        int dx = first.getX() - x;
        int dz = first.getZ() - z;
        return dx * dx + dz * dz;
    }
}
