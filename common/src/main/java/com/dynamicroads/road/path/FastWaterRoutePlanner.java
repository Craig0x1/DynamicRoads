package com.dynamicroads.road.path;

import com.dynamicroads.road.RoadConfig;
import com.dynamicroads.road.graph.NodeKind;
import com.dynamicroads.road.graph.RoadNode;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Linear-time macro route planner. It samples a coarse corridor, detours around lake/ocean
 * spans when a nearby land route exists, and bridges only water that remains unavoidable.
 */
final class FastWaterRoutePlanner {
    private static final int[] DETOUR_OFFSETS = {24, 48, 96, 160, 256, 384, 512};

    private FastWaterRoutePlanner() {
    }

    static List<RoadNode> plan(BlockPos start, BlockPos goal, TerrainSource terrain) {
        return plan(start, goal, terrain, Set.of(), 0);
    }

    static List<RoadNode> plan(BlockPos start, BlockPos goal, TerrainSource terrain,
                               Set<Long> reuseCells, long seed) {
        if (terrain == null) {
            return direct(start, goal, null);
        }
        double distance = Math.hypot(
                (double) goal.getX() - start.getX(),
                (double) goal.getZ() - start.getZ()
        );
        int sampleStep = Math.clamp((int) Math.ceil(distance / 160.0D), 4, 16);
        List<RoadNode> route = direct(start, goal, terrain, sampleStep);

        for (int pass = 0; pass < 16; pass++) {
            WaterSpan span = firstBlockingWater(route, terrain);
            if (span == null) {
                break;
            }
            List<RoadNode> detour = detour(route, span, terrain, sampleStep);
            if (detour == null) {
                break;
            }
            route = detour;
        }

        // Densify before the water/canyon scan. Narrow rivers often fall between the coarse
        // detour controls; testing every final centerline block prevents a half-placed road.
        route = denseSurface(route, terrain);
        boolean wideWater = hasExcessiveStandingWaterCrossing(route, terrain);
        List<RoadNode> hazards = new ArrayList<>();
        if (!wideWater) {
            route = finish(route, terrain);
            RoadNode hazard = firstHazard(route, terrain);
            if (hazard == null) return route;
            hazards.add(hazard);
        }
        if (distance > 96) {
            boolean reverse = false;
            for (int attempt = 0; attempt < 3; attempt++) {
                var corridor = reverse ? dryCorridor(goal, start, terrain, hazards)
                        : dryCorridor(start, goal, terrain, hazards);
                if (attempt == 0 && corridor.isEmpty()) {
                    reverse = true;
                    corridor = dryCorridor(goal, start, terrain, hazards);
                }
                if (corridor.isEmpty()) break;
                route = denseSurface(corridor, terrain);
                if (hasExcessiveStandingWaterCrossing(route, terrain)) break;
                route = finish(route, terrain);
                RoadNode hazard = firstHazard(route, terrain);
                if (hazard == null) return reverse ? List.copyOf(route.reversed()) : route;
                hazards.add(hazard);
            }
        }
        if (wideWater) return List.of();
        RoadConfig config = RoadConfig.get();
        var search = new AStarRoadFinder(terrain, reuseCells, seed, config.macroStepBlocks,
                Math.min(config.maxPathExpansions, 256), false, false);
        List<RoadNode> alternative = search.find(start, goal).nodes();
        if (alternative.isEmpty()) {
            return List.of();
        }
        route = denseSurface(alternative, terrain);
        if (hasExcessiveStandingWaterCrossing(route, terrain)) {
            return List.of();
        }
        route = finish(route, terrain);
        return firstHazard(route, terrain) != null ? List.of() : route;
    }

    private record Anchor(RoadNode node, Anchor parent, double cost, double estimate) {}

    private static List<RoadNode> dryCorridor(BlockPos start, BlockPos goal, TerrainSource terrain,
                                              List<RoadNode> hazards) {
        int stride = 24;
        int maximum = RoadConfig.get().maximumOceanCrossingBlocks;
        var target = new RoadNode(goal.getX(), goal.getY(), goal.getZ(), NodeKind.SURFACE);
        var origin = new RoadNode(start.getX(), terrain.sample(start.getX(), start.getZ()).surfaceY(),
                start.getZ(), NodeKind.SURFACE);
        var open = new PriorityQueue<>(Comparator.comparingDouble(Anchor::estimate)
                .thenComparingLong(anchor -> anchor.node().blockKey()));
        var visited = new HashSet<Long>();
        open.add(new Anchor(origin, null, 0, 0));
        while (!open.isEmpty() && visited.size() < 1024) {
            Anchor current = open.remove();
            RoadNode node = current.node();
            if (!visited.add(node.blockKey())) continue;
            if (horizontalDistance(node, target) <= maximum) {
                List<RoadNode> result = new ArrayList<>();
                if (node.blockKey() != target.blockKey()) result.add(target);
                for (Anchor cursor = current; cursor != null; cursor = cursor.parent()) result.add(cursor.node());
                Collections.reverse(result);
                return result;
            }
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    double length = Math.hypot(dx, dz);
                    for (int step = stride; step == stride || step * length <= maximum; step += stride) {
                        int nextX = node.x() + dx * step;
                        int nextZ = node.z() + dz * step;
                        if (visited.contains(RoadNode.blockKey(nextX, nextZ))) break;
                        var sample = terrain.sample(nextX, nextZ);
                        if (sample.waterDepth() > 0) continue;
                        var next = new RoadNode(nextX, sample.surfaceY(), nextZ, NodeKind.SURFACE);
                        if (hazards.stream().anyMatch(hazard -> horizontalDistance(next, hazard) < 36)) break;
                        double cost = current.cost() + step * length + 3 * Math.abs(next.y() - node.y())
                                + (step > stride ? 24 : 0);
                        open.add(new Anchor(next, current, cost, cost + 1.6 * horizontalDistance(next, target)));
                        break;
                    }
                }
            }
        }
        return List.of();
    }

    private static List<RoadNode> denseSurface(List<RoadNode> route, TerrainSource terrain) {
        return RoadPathPlanner.CatmullRomSpline.toBlockNodes(route).stream().map(node ->
                new RoadNode(node.x(), terrain.sample(node.x(), node.z()).surfaceY(),
                        node.z(), NodeKind.SURFACE)).toList();
    }

    private static List<RoadNode> finish(List<RoadNode> route, TerrainSource terrain) {
        var marked = markCanyonCrossings(route, terrain);
        var wet = RoadPathPlanner.bridgeAllWaterNodes(marked, terrain);
        return RoadPathPlanner.straightenBridgeSpans(wet, terrain);
    }

    private static RoadNode firstHazard(List<RoadNode> nodes, TerrainSource terrain) {
        List<RoadNode> graded = RoadPathPlanner.smoothSurfaceGrades(nodes);
        for (int index = 1; index < nodes.size(); index++) {
            RoadNode node = nodes.get(index);
            RoadNode previous = nodes.get(index - 1);
            int height = terrain.sample(node.x(), node.z()).surfaceY();
            if (node.isBridge()) {
                if (height > node.y() + 5) {
                    return node;
                }
                continue;
            }
            int sideX = Integer.signum(previous.z() - node.z()) * 2;
            int sideZ = Integer.signum(node.x() - previous.x()) * 2;
            boolean persistentStep = Math.abs(height - previous.y()) > 4
                    && (index + 1 == nodes.size()
                    || Math.abs(nodes.get(index + 1).y() - previous.y()) > 4);
            if (persistentStep || Math.abs(height - graded.get(index).y()) > 8
                    || Math.abs(height - previous.y()) > 8
                    || Math.abs(height - terrain.sample(node.x() + sideX, node.z() + sideZ).surfaceY()) > 8
                    || Math.abs(height - terrain.sample(node.x() - sideX, node.z() - sideZ).surfaceY()) > 8) {
                return node;
            }
        }
        return null;
    }

    private static List<RoadNode> direct(BlockPos start, BlockPos goal, TerrainSource terrain) {
        return direct(start, goal, terrain, 16);
    }

    static List<RoadNode> direct(
            BlockPos start,
            BlockPos goal,
            TerrainSource terrain,
            int step
    ) {
        int dx = goal.getX() - start.getX();
        int dz = goal.getZ() - start.getZ();
        int distance = Math.max(Math.abs(dx), Math.abs(dz));
        int segments = Math.max(2, (int) Math.ceil(distance / (double) step) * 2);
        List<RoadNode> result = new ArrayList<>(segments + 1);
        for (int segment = 0; segment <= segments; segment++) {
            double progress = (double) segment / segments;
            int x = start.getX() + (int) Math.round(dx * progress);
            int z = start.getZ() + (int) Math.round(dz * progress);
            int y = terrain == null
                    ? start.getY() + (int) Math.round(
                    (goal.getY() - start.getY()) * progress
            )
                    : terrain.sample(x, z).surfaceY();
            result.add(new RoadNode(x, y, z, NodeKind.SURFACE));
        }
        return result;
    }

    private static WaterSpan firstBlockingWater(List<RoadNode> route, TerrainSource terrain) {
        int index = 0;
        while (index < route.size()) {
            if (!isWater(route.get(index), terrain)) {
                index++;
                continue;
            }
            int start = index;
            while (index < route.size() && isWater(route.get(index), terrain)) {
                index++;
            }
            if (start > 0
                    && index < route.size()
                    && !isShortRiverCrossing(route, start, index, terrain)) {
                return new WaterSpan(start, index);
            }
        }
        return null;
    }

    private static boolean isWater(RoadNode node, TerrainSource terrain) {
        return terrain.sample(node.x(), node.z()).waterDepth() > 0;
    }

    private static boolean isShortRiverCrossing(
            List<RoadNode> route,
            int start,
            int end,
            TerrainSource terrain
    ) {
        for (int index = start; index < end; index++) {
            RoadNode node = route.get(index);
            if (!terrain.isRiver(node.x(), node.z())) {
                return false;
            }
        }
        RoadNode before = route.get(start - 1);
        RoadNode after = route.get(end);
        double width = Math.hypot(
                (double) after.x() - before.x(),
                (double) after.z() - before.z()
        );
        return width <= RoadConfig.get().maximumOceanCrossingBlocks;
    }

    private static boolean hasExcessiveStandingWaterCrossing(
            List<RoadNode> route,
            TerrainSource terrain
    ) {
        int maximum = RoadConfig.get().maximumOceanCrossingBlocks;
        int index = 0;
        while (index < route.size()) {
            if (!isStandingWater(route.get(index), terrain)) {
                index++;
                continue;
            }
            int start = index;
            while (index < route.size() && isStandingWater(route.get(index), terrain)) {
                index++;
            }
            if (start == 0 || index >= route.size()) {
                return true;
            }
            RoadNode before = route.get(start - 1);
            RoadNode after = route.get(index);
            double crossingWidth = Math.hypot(
                    (double) after.x() - before.x(),
                    (double) after.z() - before.z()
            );
            if (crossingWidth > maximum) {
                return true;
            }
        }
        return false;
    }

    private static boolean isStandingWater(RoadNode node, TerrainSource terrain) {
        return terrain.sample(node.x(), node.z()).waterDepth() > 0;
    }

    private static boolean isOcean(RoadNode node, TerrainSource terrain) {
        return terrain.isOcean(node.x(), node.z())
                && terrain.sample(node.x(), node.z()).waterDepth() > 0;
    }

    static List<RoadNode> markCanyonCrossings(
            List<RoadNode> route,
            TerrainSource terrain
    ) {
        List<RoadNode> result = new ArrayList<>(route);
        int minimumDrop = RoadConfig.get().terrainBridgeMinimumDropBlocks;
        int descentScan = RoadConfig.get().terrainBridgeDescentScanBlocks;
        int bankIndex = 0;
        while (bankIndex < result.size() - 2) {
            RoadNode bank = result.get(bankIndex);
            if (bank.isBridge() || result.get(bankIndex + 1).y() >= bank.y()
                    || terrain.sample(bank.x(), bank.z()).isWater()) {
                bankIndex++;
                continue;
            }

            int lowestY = bank.y();
            int lowestIndex = -1;
            int descentEnd = Math.min(result.size() - 1, bankIndex + descentScan);
            for (int cursor = bankIndex + 1; cursor <= descentEnd; cursor++) {
                RoadNode candidate = result.get(cursor);
                if (candidate.y() < lowestY) {
                    lowestY = candidate.y();
                    lowestIndex = cursor;
                }
            }
            if (lowestIndex < 0 || bank.y() - lowestY < minimumDrop) {
                bankIndex++;
                continue;
            }

            int spanEnd = -1;
            for (int cursor = lowestIndex + 1; cursor < result.size(); cursor++) {
                RoadNode candidate = result.get(cursor);
                if (horizontalDistance(bank, candidate) > 100) {
                    break;
                }
                if (candidate.y() < lowestY) {
                    lowestY = candidate.y();
                    lowestIndex = cursor;
                    continue;
                }
                if (candidate.y() > bank.y() + 1) {
                    break;
                }
                if (Math.abs(candidate.y() - bank.y()) <= 1
                        && candidate.y() - lowestY >= minimumDrop
                        && !terrain.sample(candidate.x(), candidate.z()).isWater()
                        && clearRay(bank, candidate, terrain)) {
                    spanEnd = cursor;
                    break;
                }
            }
            if (spanEnd < 0) {
                bankIndex++;
                continue;
            }
            for (int nodeIndex = bankIndex + 1; nodeIndex < spanEnd; nodeIndex++) {
                RoadNode node = result.get(nodeIndex);
                result.set(nodeIndex, new RoadNode(
                        node.x(),
                        node.y(),
                        node.z(),
                        NodeKind.BRIDGE
                ));
            }
            bankIndex = spanEnd;
        }
        return result;
    }

    private static boolean clearRay(RoadNode bank, RoadNode rim, TerrainSource terrain) {
        int dx = rim.x() - bank.x();
        int dz = rim.z() - bank.z();
        int steps = Math.max(Math.abs(dx), Math.abs(dz));
        int deck = Math.max(bank.y(), rim.y());
        for (int step = 1; step < steps; step++) {
            int x = bank.x() + (int) Math.round((double) dx * step / steps);
            int z = bank.z() + (int) Math.round((double) dz * step / steps);
            if (terrain.sample(x, z).surfaceY() > deck + 1) return false;
        }
        return true;
    }

    private static double horizontalDistance(RoadNode first, RoadNode second) {
        return Math.hypot(
                (double) second.x() - first.x(),
                (double) second.z() - first.z()
        );
    }

    private static List<RoadNode> detour(
            List<RoadNode> route,
            WaterSpan span,
            TerrainSource terrain,
            int sampleStep
    ) {
        RoadNode before = route.get(span.start() - 1);
        RoadNode after = route.get(span.end());
        int dx = after.x() - before.x();
        int dz = after.z() - before.z();
        int perpendicularX = -Integer.signum(dz);
        int perpendicularZ = Integer.signum(dx);
        if (perpendicularX == 0 && perpendicularZ == 0) {
            return null;
        }

        for (int offset : DETOUR_OFFSETS) {
            for (int sign : new int[]{1, -1}) {
                RoadNode entry = new RoadNode(
                        before.x() + perpendicularX * offset * sign,
                        before.y(),
                        before.z() + perpendicularZ * offset * sign,
                        NodeKind.SURFACE
                );
                RoadNode exit = new RoadNode(
                        after.x() + perpendicularX * offset * sign,
                        after.y(),
                        after.z() + perpendicularZ * offset * sign,
                        NodeKind.SURFACE
                );
                if (!lineClear(before, entry, terrain, sampleStep)
                        || !lineClear(entry, exit, terrain, sampleStep)
                        || !lineClear(exit, after, terrain, sampleStep)) {
                    continue;
                }
                List<RoadNode> combined = new ArrayList<>(
                        route.size() + offset * 2 / sampleStep + 4
                );
                combined.addAll(route.subList(0, span.start()));
                appendLine(combined, entry, exit, terrain, sampleStep);
                combined.addAll(route.subList(span.end(), route.size()));
                return combined;
            }
        }
        return null;
    }

    private static boolean lineClear(
            RoadNode start,
            RoadNode end,
            TerrainSource terrain,
            int step
    ) {
        int distance = Math.max(
                Math.abs(end.x() - start.x()),
                Math.abs(end.z() - start.z())
        );
        int segments = Math.max(1, (int) Math.ceil(distance / (double) step));
        for (int segment = 0; segment <= segments; segment++) {
            double progress = (double) segment / segments;
            int x = start.x() + (int) Math.round((end.x() - start.x()) * progress);
            int z = start.z() + (int) Math.round((end.z() - start.z()) * progress);
            if (terrain.sample(x, z).waterDepth() > 0 && !terrain.isRiver(x, z)) {
                return false;
            }
        }
        return true;
    }

    private static void appendLine(
            List<RoadNode> output,
            RoadNode start,
            RoadNode end,
            TerrainSource terrain,
            int step
    ) {
        int distance = Math.max(
                Math.abs(end.x() - start.x()),
                Math.abs(end.z() - start.z())
        );
        int segments = Math.max(1, (int) Math.ceil(distance / (double) step));
        for (int segment = 0; segment <= segments; segment++) {
            double progress = (double) segment / segments;
            int x = start.x() + (int) Math.round((end.x() - start.x()) * progress);
            int z = start.z() + (int) Math.round((end.z() - start.z()) * progress);
            int y = terrain.sample(x, z).surfaceY();
            if (output.isEmpty()
                    || output.getLast().blockKey() != RoadNode.blockKey(x, z)) {
                output.add(new RoadNode(x, y, z, NodeKind.SURFACE));
            }
        }
    }

    private record WaterSpan(int start, int end) {
    }
}
