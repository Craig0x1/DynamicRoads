package com.dynamicroads.road.path;

import com.dynamicroads.road.RoadConfig;
import com.dynamicroads.road.graph.NodeKind;
import com.dynamicroads.road.graph.RoadEdge;
import com.dynamicroads.road.graph.RoadNode;
import com.dynamicroads.road.town.TownSnapshot;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;

public final class RoadPathPlanner {
    private static final int LOCAL_STEP = 1;
    private static final int MIN_SHARED_RUN = 48;
    private static final int CORRIDOR_RADIUS = 24;
    /** Smoothed macro segments are densified so consecutive nodes touch by at most one block. */
    static final int SMOOTH_STEP = 1;

    private RoadPathPlanner() {
    }

    public static RoadEdge shareApproaches(RoadEdge planned, List<RoadEdge> roads) {
        if (planned == null || planned.nodes().size() < MIN_SHARED_RUN) return planned;
        List<RoadNode> nodes = planned.nodes();
        for (boolean reverse : new boolean[]{false, true}) {
            var town = reverse ? planned.toTown() : planned.fromTown();
            List<RoadNode> route = reverse ? nodes.reversed() : nodes;
            int split = 0;
            List<RoadNode> shared = List.of();
            for (RoadEdge road : roads) {
                if (road.fromTown().equals(town) || road.toTown().equals(town)) {
                    List<RoadNode> existing = road.fromTown().equals(town) ? road.nodes() : road.nodes().reversed();
                    int cursor = 0;
                    for (int index = 0; index < route.size() - 1 && cursor < existing.size(); index++) {
                        RoadNode next = route.get(index);
                        int best = cursor;
                        for (int probe = cursor + 1; probe < Math.min(existing.size(), cursor + 5); probe++) {
                            if (distanceSquared(next, existing.get(probe)) < distanceSquared(next, existing.get(best))) best = probe;
                        }
                        RoadNode match = existing.get(best);
                        int distance = distanceSquared(next, match);
                        if (distance > CORRIDOR_RADIUS * CORRIDOR_RADIUS || Math.abs(next.y() - match.y()) > 6) break;
                        cursor = best;
                        if (index <= split || Math.min(index, cursor) < MIN_SHARED_RUN || cursor > index * 1.25
                                || index > cursor * 1.25 || distance > 2) continue;
                        if (next.kind() != NodeKind.SURFACE || match.kind() != NodeKind.SURFACE
                                || Math.abs(next.y() - match.y()) > (distance == 0 ? 0 : 1) || route.get(index + 1).isBridge()
                                || existing.get(cursor - 1).isBridge()) continue;
                        split = index;
                        shared = existing.subList(0, cursor + (distance == 0 ? 0 : 1));
                    }
                }
            }
            if (split == 0 || shared.equals(route.subList(0, split))) continue;
            List<RoadNode> joined = new ArrayList<>(shared);
            joined.addAll(route.subList(split, route.size()));
            if (joined.stream().map(RoadNode::blockKey).distinct().count() == joined.size()) {
                nodes = reverse ? joined.reversed() : joined;
            }
        }
        return nodes == planned.nodes() ? planned : new RoadEdge(planned.fromTown(), planned.toTown(),
                planned.loop(), planned.cost(), nodes);
    }

    private static int distanceSquared(RoadNode first, RoadNode second) {
        int dx = first.x() - second.x();
        int dz = first.z() - second.z();
        return dx * dx + dz * dz;
    }

    public static RoadEdge plan(
            long seed,
            TownSnapshot first,
            TownSnapshot second,
            TerrainSource source,
            Set<Long> reuseCells,
            boolean loop
    ) {
        Objects.requireNonNull(first, "first");
        Objects.requireNonNull(second, "second");
        TerrainSource terrain = RouteTerrain.cached(source);
        List<RoadNode> firstLocal = localExit(first, second.center(), terrain, reuseCells);
        if (firstLocal.isEmpty()) return null;
        List<RoadNode> secondLocal = localExit(second, first.center(), terrain, reuseCells);
        if (secondLocal.isEmpty()) return null;
        BlockPos macroStart = firstLocal.getLast().pos();
        BlockPos macroGoal = secondLocal.getLast().pos();
        long horizontalDistance = Math.round(Math.hypot(
                (double) macroGoal.getX() - macroStart.getX(),
                (double) macroGoal.getZ() - macroStart.getZ()
        ));
        List<RoadNode> smoothMacro = terrain == null
                ? engineeredRoute(macroStart, macroGoal)
                : FastWaterRoutePlanner.plan(macroStart, macroGoal, terrain, reuseCells, seed);
        if (smoothMacro.isEmpty()) {
            return null;
        }
        int macroCost = Math.max(1, Math.round((float) horizontalDistance));

        List<RoadNode> secondEntry = new ArrayList<>(secondLocal);
        Collections.reverse(secondEntry);

        List<RoadNode> combined = new ArrayList<>(firstLocal.size() + smoothMacro.size() + secondEntry.size());
        appendUnique(combined, firstLocal);
        appendUnique(combined, smoothMacro);
        appendUnique(combined, secondEntry);

        if (combined.size() < 2 || !joins(combined, firstLocal.getFirst(), secondLocal.getFirst())
                || !continuous(combined, LOCAL_STEP)) {
            return null;
        }
        combined = bridgeNarrowOceanGaps(combined, terrain);
        combined = bridgeAllWaterNodes(combined, terrain);
        combined = smoothSurfaceGrades(combined);
        if (terrain != null) {
            combined = combined.stream().map(node -> node.isBridge()
                    ? new RoadNode(node.x(), node.y(), node.z(), node.kind(),
                    terrain.biomeAt(node.x(), node.y(), node.z()),
                    Math.max(0, node.y() - terrain.sample(node.x(), node.z()).oceanFloorY()))
                    : node).toList();
        }
        return new RoadEdge(
                first.id(),
                second.id(),
                loop,
                macroCost + firstLocal.size() + secondLocal.size(),
                combined
        );
    }

    /**
     * Removes one-column divots and isolated bumps from land roads. Placement uses this grade as
     * its target and fills foundations beneath it, so the path stays visually continuous instead
     * of chasing every terrain voxel. Bridges are left untouched and retain their straight deck.
     */
    static List<RoadNode> smoothSurfaceGrades(List<RoadNode> nodes) {
        if (nodes == null || nodes.isEmpty()) {
            return nodes == null ? List.of() : List.copyOf(nodes);
        }
        int[] heights = nodes.stream().mapToInt(RoadNode::y).toArray();
        for (int pass = 0; pass < 2; pass++) {
            int[] smoothed = heights.clone();
            for (int index = 1; index < nodes.size() - 1; index++) {
                RoadNode previous = nodes.get(index - 1);
                RoadNode current = nodes.get(index);
                RoadNode next = nodes.get(index + 1);
                if (current.kind() != NodeKind.SURFACE
                        || previous.kind() != NodeKind.SURFACE
                        || next.kind() != NodeKind.SURFACE) {
                    continue;
                }
                int first = heights[index - 1];
                int middle = heights[index];
                int last = heights[index + 1];
                smoothed[index] = Math.max(
                        Math.min(first, middle),
                        Math.min(Math.max(first, middle), last)
                );
            }
            heights = smoothed;
        }

        int maximumGrade = RoadConfig.get().maximumRoadGradeBlocks;
        for (int index = 1; index < nodes.size(); index++) {
            RoadNode previous = nodes.get(index - 1);
            if (nodes.get(index).kind() == NodeKind.SURFACE
                    && (previous.kind() == NodeKind.SURFACE || previous.isBridge())) {
                int reference = heights[index - 1] + (previous.isBridge() ? 1 : 0);
                heights[index] = Math.clamp(
                        heights[index],
                        reference - maximumGrade,
                        reference + maximumGrade
                );
            }
        }
        for (int index = nodes.size() - 2; index >= 0; index--) {
            RoadNode next = nodes.get(index + 1);
            if (nodes.get(index).kind() == NodeKind.SURFACE
                    && (next.kind() == NodeKind.SURFACE || next.isBridge())) {
                int reference = heights[index + 1] + (next.isBridge() ? 1 : 0);
                heights[index] = Math.clamp(
                        heights[index],
                        reference - maximumGrade,
                        reference + maximumGrade
                );
            }
        }

        carveHillsides(nodes, heights, maximumGrade);
        List<RoadNode> result = new ArrayList<>(nodes.size());
        for (int index = 0; index < nodes.size(); index++) {
            RoadNode node = nodes.get(index);
            result.add(new RoadNode(node.x(), heights[index], node.z(), node.kind()));
        }
        return List.copyOf(result);
    }

    private static void carveHillsides(List<RoadNode> nodes, int[] heights, int maximumGrade) {
        int radius = 4;
        if (maximumGrade == 0 || heights.length <= 2 * radius) return;
        int[] profile = heights.clone();
        int landRun = 0;
        for (int end = 0; end < profile.length; end++) {
            landRun = nodes.get(end).kind() == NodeKind.SURFACE ? landRun + 1 : 0;
            if (landRun <= 2 * radius) continue;
            int index = end - radius;
            int height = profile[index];
            if (height != nodes.get(index).y()) continue;
            int lowerBank = Math.min(profile[index - radius], profile[end]);
            if (height - lowerBank >= 2) heights[index]--;
        }
        for (int index = 1; index < heights.length; index++) {
            if (heights[index] < profile[index] && heights[index - 1] - heights[index] > maximumGrade) {
                heights[index] = profile[index];
            }
        }
        for (int index = heights.length - 2; index >= 0; index--) {
            if (heights[index] < profile[index] && heights[index + 1] - heights[index] > maximumGrade) {
                heights[index] = profile[index];
            }
        }
    }

    static List<RoadNode> bridgeNarrowOceanGaps(
            List<RoadNode> nodes,
            TerrainSource terrain
    ) {
        if (nodes == null || nodes.isEmpty() || terrain == null) {
            return nodes == null ? List.of() : List.copyOf(nodes);
        }
        List<RoadNode> result = new ArrayList<>(nodes);
        int minimum = RoadConfig.get().islandBridgeMinimumGapBlocks;
        int maximum = RoadConfig.get().islandBridgeMaximumGapBlocks;
        int index = 0;
        while (index < result.size()) {
            if (!isOceanWater(result.get(index), terrain)) {
                index++;
                continue;
            }
            int start = index;
            while (index < result.size() && isOceanWater(result.get(index), terrain)) {
                index++;
            }
            int gap = index - start;
            if (start == 0
                    || index >= result.size()
                    || isOceanWater(result.get(start - 1), terrain)
                    || isOceanWater(result.get(index), terrain)
                    || gap < minimum
                    || gap > maximum) {
                continue;
            }
            int bridgeStart = Math.max(0, start - 2);
            int bridgeEnd = Math.min(result.size(), index + 2);
            for (int bridgeIndex = bridgeStart; bridgeIndex < bridgeEnd; bridgeIndex++) {
                RoadNode node = result.get(bridgeIndex);
                result.set(bridgeIndex, new RoadNode(
                        node.x(),
                        node.y(),
                        node.z(),
                        NodeKind.BRIDGE
                ));
            }
        }
        return List.copyOf(result);
    }

    private static List<RoadNode> localExit(TownSnapshot town, BlockPos goal, TerrainSource terrain,
                                             Set<Long> reuseCells) {
        BlockPos center = town.center();
        double heading = Math.atan2(goal.getZ() - center.getZ(), goal.getX() - center.getX());
        List<RoadNode> fallback = List.of();
        for (int turn : new int[]{0, 1, -1, 2, -2, 3, -3, 4}) {
            double angle = heading + turn * Math.PI / 4;
            BlockPos direction = turn == 0 ? goal : center.offset((int) Math.round(128 * Math.cos(angle)),
                    0, (int) Math.round(128 * Math.sin(angle)));
            var local = TownLocalPathPlanner.centerToExit(town, direction, reuseCells);
            if (!continuous(local, LOCAL_STEP)) {
                if (turn != 0) continue;
                local = TownLocalPathPlanner.emergencyCenterToExit(town, direction, reuseCells);
            }
            if (terrain == null) return local;
            var dry = dryExit(local, terrain);
            if (dry.size() > 1) return dry;
            if (!dry.isEmpty()) fallback = dry;
        }
        return fallback;
    }

    private static List<RoadNode> dryExit(List<RoadNode> local, TerrainSource terrain) {
        int lastBank = -1;
        for (int index = 0; index < local.size(); index++) {
            RoadNode node = local.get(index);
            if (terrain.sample(node.x(), node.z()).waterDepth() == 0) {
                if (index - Math.max(0, lastBank) > RoadConfig.get().maximumOceanCrossingBlocks) break;
                lastBank = index;
            }
        }
        return local.subList(0, lastBank + 1);
    }

    private static boolean isOceanWater(RoadNode node, TerrainSource terrain) {
        return terrain.sample(node.x(), node.z()).waterDepth() > 0
                && terrain.isOcean(node.x(), node.z());
    }

    static List<RoadNode> bridgeAllWaterNodes(
            List<RoadNode> nodes,
            TerrainSource terrain
    ) {
        if (nodes == null || nodes.isEmpty() || terrain == null) {
            return nodes == null ? List.of() : List.copyOf(nodes);
        }
        List<RoadNode> result = new ArrayList<>(nodes);
        for (int index = 0; index < result.size(); index++) {
            RoadNode node = result.get(index);
            if (node.isBridge()) continue;
            TerrainSample sample = terrain.sample(node.x(), node.z());
            if (sample.waterDepth() > 0) {
                result.set(index, new RoadNode(
                        node.x(),
                        Math.max(node.y(), sample.surfaceY() + 1),
                        node.z(),
                        NodeKind.BRIDGE
                ));
            }
        }
        return List.copyOf(result);
    }

    /**
     * Rebuilds a coarse route so bridge spans are single, straight axes. Land portions are
     * smoothed independently and the two bridge abutments become the only transition modules.
     * This prevents Catmull-Rom overshoot from curving a deck into the water it is meant to cross.
     */
    static List<RoadNode> straightenBridgeSpans(List<RoadNode> nodes) {
        return straightenBridgeSpans(nodes, null);
    }

    static List<RoadNode> straightenBridgeSpans(List<RoadNode> nodes, TerrainSource terrain) {
        if (nodes == null || nodes.isEmpty()) {
            return nodes == null ? List.of() : List.copyOf(nodes);
        }
        List<RoadNode> normalized = new ArrayList<>(nodes);
        for (BridgeRange range : bridgeRanges(normalized)) {
            boolean changed = true;
            while (changed) {
                changed = false;
                if (range.start() > 0 && !normalized.get(range.start() - 1).isBridge()) {
                    RoadNode bank = normalized.get(range.start() - 1);
                    normalized.set(range.start() - 1, bridge(bank));
                    changed = true;
                }
                if (range.end() < normalized.size()
                        && !normalized.get(range.end()).isBridge()) {
                    RoadNode bank = normalized.get(range.end());
                    normalized.set(range.end(), bridge(bank));
                    changed = true;
                }
            }
        }

        List<BridgeRange> spans = bridgeRanges(normalized);
        if (spans.isEmpty()) {
            return CatmullRomSpline.toBlockNodes(normalized);
        }

        List<RoadNode> result = new ArrayList<>(normalized.size() * 2);
        int landStart = 0;
        for (BridgeRange span : spans) {
            appendSmoothedLand(result, normalized.subList(landStart, span.start() + 1));
            appendStraightBridge(
                    result,
                    normalized.get(span.start()),
                    normalized.get(span.end() - 1),
                    terrain
            );
            landStart = span.end() - 1;
        }
        appendSmoothedLand(result, normalized.subList(landStart, normalized.size()));
        return List.copyOf(result);
    }

    private static List<BridgeRange> bridgeRanges(List<RoadNode> nodes) {
        List<BridgeRange> ranges = new ArrayList<>();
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
            ranges.add(new BridgeRange(start, index));
        }
        return ranges;
    }

    private static void appendSmoothedLand(List<RoadNode> output, List<RoadNode> controls) {
        if (controls.isEmpty()) {
            return;
        }
        List<RoadNode> land = new ArrayList<>(controls.size());
        for (RoadNode control : controls) {
            land.add(new RoadNode(
                    control.x(), control.y(), control.z(), NodeKind.SURFACE
            ));
        }
        appendUniqueNodes(output, CatmullRomSpline.toBlockNodes(land));
    }

    private static void appendStraightBridge(
            List<RoadNode> output,
            RoadNode start,
            RoadNode end,
            TerrainSource terrain
    ) {
        int dx = end.x() - start.x();
        int dz = end.z() - start.z();
        int steps = Math.max(Math.abs(dx), Math.abs(dz));
        // Surface-node heights are sampled from the first free block, while the physical road
        // block is one lower. Using surfaceY - 1 makes the bridge deck meet the land road flush.
        int deckY = Math.max(start.y(), end.y()) - 1;
        if (terrain != null) {
            deckY = Math.max(deckY, minimumWaterDeckY(start, end, steps, terrain));
        }
        if (steps == 0) {
            RoadNode bridge = new RoadNode(start.x(), deckY, start.z(), NodeKind.BRIDGE);
            if (!output.isEmpty() && output.getLast().blockKey() == bridge.blockKey()) {
                output.set(output.size() - 1, bridge);
            } else {
                output.add(bridge);
            }
            return;
        }
        if (!output.isEmpty() && output.getLast().blockKey() == start.blockKey()) {
            output.set(output.size() - 1, new RoadNode(
                    start.x(), deckY, start.z(), NodeKind.BRIDGE
            ));
        }
        for (int step = 0; step <= steps; step++) {
            int x = start.x() + (int) Math.round((double) dx * step / steps);
            int z = start.z() + (int) Math.round((double) dz * step / steps);
            RoadNode node = new RoadNode(x, deckY, z, NodeKind.BRIDGE);
            if (output.isEmpty() || output.getLast().blockKey() != node.blockKey()) {
                output.add(node);
            }
        }
    }

    private static int minimumWaterDeckY(
            RoadNode start,
            RoadNode end,
            int steps,
            TerrainSource terrain
    ) {
        int minimum = Integer.MIN_VALUE;
        int dx = end.x() - start.x();
        int dz = end.z() - start.z();
        for (int step = 0; step <= steps; step++) {
            int x = start.x() + (int) Math.round((double) dx * step / steps);
            int z = start.z() + (int) Math.round((double) dz * step / steps);
            TerrainSample sample = terrain.sample(x, z);
            if (sample.waterDepth() > 0) {
                minimum = Math.max(minimum, sample.surfaceY() + 1);
            }
        }
        return minimum;
    }

    private static void appendUniqueNodes(List<RoadNode> output, List<RoadNode> nodes) {
        for (RoadNode node : nodes) {
            if (output.isEmpty() || output.getLast().blockKey() != node.blockKey()) {
                output.add(node);
            }
        }
    }

    private static RoadNode bridge(RoadNode node) {
        return node.isBridge() ? node : new RoadNode(
                node.x(), node.y(), node.z(), NodeKind.BRIDGE
        );
    }

    private record BridgeRange(int start, int end) {
    }

    private static List<RoadNode> engineeredRoute(BlockPos start, BlockPos goal) {
        int dx = goal.getX() - start.getX();
        int dz = goal.getZ() - start.getZ();
        int steps = Math.max(Math.abs(dx), Math.abs(dz));
        if (steps == 0) {
            return List.of(new RoadNode(
                    start.getX(), start.getY(), start.getZ(), NodeKind.SURFACE
            ));
        }
        int controlStride = Math.max(1, Math.min(24, steps / 2048 + 1));
        List<RoadNode> controls = new ArrayList<>();
        controls.add(new RoadNode(start.getX(), start.getY(), start.getZ(), NodeKind.SURFACE));
        for (int step = controlStride; step < steps; step += controlStride) {
            int x = start.getX() + Math.round((float) dx * step / steps);
            int z = start.getZ() + Math.round((float) dz * step / steps);
            int y = start.getY() + (int) Math.round(
                    (double) (goal.getY() - start.getY()) * step / steps
            );
            controls.add(new RoadNode(x, y, z, NodeKind.SURFACE));
        }
        controls.add(new RoadNode(goal.getX(), goal.getY(), goal.getZ(), NodeKind.SURFACE));
        return CatmullRomSpline.toBlockNodes(controls);
    }

    /** True when consecutive nodes are at most {@code maxStep} blocks apart on both axes. */
    public static boolean continuous(List<RoadNode> nodes, int maxStep) {
        if (nodes == null || nodes.isEmpty() || maxStep < 0) {
            return false;
        }
        for (int index = 1; index < nodes.size(); index++) {
            RoadNode previous = nodes.get(index - 1);
            RoadNode current = nodes.get(index);
            long dx = Math.abs((long) previous.x() - current.x());
            long dz = Math.abs((long) previous.z() - current.z());
            if (Math.max(dx, dz) > maxStep) {
                return false;
            }
        }
        return true;
    }

    /**
     * The macro portion must start and end on the local exits it was planned between;
     * otherwise the joined edge would not actually span the two towns.
     */
    private static boolean joins(List<RoadNode> macro, RoadNode firstExit, RoadNode secondExit) {
        return !macro.isEmpty()
                && macro.getFirst().blockKey() == firstExit.blockKey()
                && macro.getLast().blockKey() == secondExit.blockKey();
    }

    private static void appendUnique(List<RoadNode> destination, List<RoadNode> input) {
        for (RoadNode node : input) {
            if (destination.isEmpty() || destination.getLast().blockKey() != node.blockKey()) {
                destination.add(node);
            } else if (node.isBridge()) {
                destination.set(destination.size() - 1, node);
            }
        }
    }

    /** Package-private for continuity tests; not part of the planner's public surface. */
    static final class CatmullRomSpline {
        private CatmullRomSpline() {
        }

        static List<RoadNode> toBlockNodes(List<RoadNode> controlPoints) {
            if (controlPoints == null || controlPoints.isEmpty()) {
                return List.of();
            }
            if (controlPoints.size() < 2) {
                return controlPoints;
            }
            List<RoadNode> sampled = new ArrayList<>();
            for (int index = 0; index < controlPoints.size() - 1; index++) {
                RoadNode first = controlPoints.get(Math.max(0, index - 1));
                RoadNode second = controlPoints.get(index);
                RoadNode third = controlPoints.get(index + 1);
                RoadNode fourth = controlPoints.get(Math.min(controlPoints.size() - 1, index + 2));
                for (RoadNode node : interpolateSegment(first, second, third, fourth)) {
                    appendConnected(sampled, node);
                }
            }
            return List.copyOf(sampled);
        }

        /**
         * Appends {@code next}, inserting blocks along the way when a rounded spline sample
         * lands more than one block from its predecessor. Overshoot and self-overlapping
         * control points can otherwise leave a gap in the centerline.
         */
        private static void appendConnected(List<RoadNode> output, RoadNode next) {
            if (output.isEmpty()) {
                output.add(next);
                return;
            }
            RoadNode previous = output.getLast();
            long dx = (long) next.x() - previous.x();
            long dz = (long) next.z() - previous.z();
            long steps = Math.max(Math.abs(dx), Math.abs(dz));
            if (steps == 0) {
                return;
            }
            NodeKind kind = next.isBridge() || previous.isBridge() ? NodeKind.BRIDGE : next.kind();
            for (long step = 1; step <= steps; step++) {
                int x = (int) (previous.x() + Math.round((double) dx * step / steps));
                int z = (int) (previous.z() + Math.round((double) dz * step / steps));
                int y = (int) Math.round(previous.y() + (double) (next.y() - previous.y()) * step / steps);
                output.add(new RoadNode(x, y, z, step == steps ? next.kind() : kind));
            }
        }

        private static List<RoadNode> interpolateSegment(
                RoadNode first,
                RoadNode second,
                RoadNode third,
                RoadNode fourth
        ) {
            double dx = third.x() - second.x();
            double dz = third.z() - second.z();
            int samples = Math.max(1, (int) Math.ceil(Math.hypot(dx, dz)));
            List<RoadNode> nodes = new ArrayList<>(samples + 1);
            for (int sample = 0; sample <= samples; sample++) {
                double t = (double) sample / samples;
                double x = catmullRom(first.x(), second.x(), third.x(), fourth.x(), t);
                double y = catmullRom(first.y(), second.y(), third.y(), fourth.y(), t);
                double z = catmullRom(first.z(), second.z(), third.z(), fourth.z(), t);
                nodes.add(new RoadNode(
                        (int) Math.round(x),
                        (int) Math.round(y),
                        (int) Math.round(z),
                        second.isBridge() || third.isBridge() ? NodeKind.BRIDGE : NodeKind.SURFACE
                ));
            }
            return nodes;
        }

        private static double catmullRom(double p0, double p1, double p2, double p3, double t) {
            double t2 = t * t;
            double t3 = t2 * t;
            return 0.5D * (
                    2.0D * p1
                            + (-p0 + p2) * t
                            + (2.0D * p0 - 5.0D * p1 + 4.0D * p2 - p3) * t2
                            + (-p0 + 3.0D * p1 - 3.0D * p2 + p3) * t3
            );
        }
    }
}
