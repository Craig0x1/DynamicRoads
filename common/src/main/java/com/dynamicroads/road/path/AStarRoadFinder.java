package com.dynamicroads.road.path;

import com.dynamicroads.road.RoadConfig;
import com.dynamicroads.road.graph.NodeKind;
import com.dynamicroads.road.graph.RoadNetworkSavedData;
import com.dynamicroads.road.graph.RoadNode;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Weighted macro-A*. Every coordinate is a noise-sampled road candidate; no chunk or block reads
 * occur on the planner thread.
 */
public final class AStarRoadFinder {
    private enum WaterKind {
        LAND,
        RIVER,
        LAKE,
        OCEAN
    }

    private static final int[][] DIRECTIONS = {
            {1, 0}, {-1, 0}, {0, 1}, {0, -1},
            {1, 1}, {1, -1}, {-1, 1}, {-1, -1}
    };

    private final TerrainSource terrain;
    private final int step;
    private final int maximumExpansions;
    private final int bridgeMaximumDepth;
    private final double reuseCostMultiplier;
    private final Set<Long> reuseCells;
    private final long seed;
    private final boolean allowOcean;
    private final boolean allowLake;

    public AStarRoadFinder(TerrainSource terrain, Set<Long> reuseCells, long seed) {
        this(
                terrain,
                reuseCells,
                seed,
                RoadConfig.get().macroStepBlocks,
                RoadConfig.get().maxPathExpansions,
                true,
                true
        );
    }

    AStarRoadFinder(
            TerrainSource terrain,
            Set<Long> reuseCells,
            long seed,
            int step,
            int maximumExpansions
    ) {
        this(terrain, reuseCells, seed, step, maximumExpansions, true, true);
    }

    AStarRoadFinder(
            TerrainSource terrain,
            Set<Long> reuseCells,
            long seed,
            int step,
            int maximumExpansions,
            boolean allowOcean,
            boolean allowLake
    ) {
        RoadConfig config = RoadConfig.get();
        this.terrain = RouteTerrain.cached(terrain);
        this.step = Math.max(4, step);
        this.maximumExpansions = Math.max(1, maximumExpansions);
        this.bridgeMaximumDepth = config.bridgeMaximumDepth;
        this.reuseCostMultiplier = config.roadReuseCostMultiplier;
        this.reuseCells = Set.copyOf(reuseCells);
        this.seed = seed;
        this.allowOcean = allowOcean;
        this.allowLake = allowLake;
    }

    /**
     * Returns {@link PathResult#failed()} when the search cannot reach the goal within its
     * budget. A straight line is deliberately not substituted: it would cross whatever
     * terrain the search refused to traverse.
     */
    public PathResult find(BlockPos start, BlockPos goal) {
        if (start == null || goal == null) {
            return PathResult.failed();
        }
        Candidate startCandidate = this.candidate(start.getX(), start.getZ());
        Pair startPair = new Pair(startCandidate.x, startCandidate.z);
        Pair goalPair = new Pair(goal.getX(), goal.getZ());

        Map<Long, Integer> bestCosts = new HashMap<>();
        Map<Long, Pair> parents = new HashMap<>();
        Set<Long> closed = new HashSet<>();
        PriorityQueue<QueueEntry> open = new PriorityQueue<>(
                Comparator.comparingLong(QueueEntry::estimatedTotal)
                        .thenComparingInt(entry -> entry.pair.x)
                        .thenComparingInt(entry -> entry.pair.z)
        );

        bestCosts.put(startPair.key(), 0);
        open.add(new QueueEntry(startPair, heuristic(startPair, goalPair)));
        Pair reached = null;
        int expansions = 0;

        while (!open.isEmpty() && expansions++ < this.maximumExpansions) {
            Pair current = open.poll().pair;
            if (!closed.add(current.key())) {
                continue;
            }
            if (current.distanceSquared(goalPair) <= (long) this.step * this.step * 2L
                    && safeSegment(current, goalPair)) {
                reached = current;
                break;
            }

            Candidate currentCandidate = this.candidate(current.x, current.z);
            for (int[] direction : DIRECTIONS) {
                int nextX = current.x + direction[0] * this.step;
                int nextZ = current.z + direction[1] * this.step;
                Pair next = new Pair(nextX, nextZ);
                if (closed.contains(next.key())) {
                    continue;
                }

                Candidate nextCandidate = this.candidate(nextX, nextZ);
                if (!this.isTraversable(nextCandidate) || !safeSegment(current, next)) {
                    continue;
                }
                int moveCost = this.moveCost(current, currentCandidate, next, nextCandidate);
                int totalCost = bestCosts.get(current.key()) + moveCost;
                if (totalCost >= bestCosts.getOrDefault(next.key(), Integer.MAX_VALUE)) {
                    continue;
                }

                bestCosts.put(next.key(), totalCost);
                parents.put(next.key(), current);
                open.add(new QueueEntry(next, totalCost + heuristic(next, goalPair)));
            }
        }

        if (reached == null) {
            return PathResult.failed();
        }

        List<RoadNode> macro = new ArrayList<>();
        Pair cursor = reached;
        while (cursor != null) {
            Candidate sampled = this.candidate(cursor.x, cursor.z);
            macro.add(new RoadNode(
                    sampled.x,
                    sampled.roadY,
                    sampled.z,
                    sampled.bridge ? NodeKind.BRIDGE : NodeKind.SURFACE
            ));
            Pair parent = parents.get(cursor.key());
            // Only the start of the search is allowed to lack a parent; a missing link
            // elsewhere means the reconstruction data is inconsistent.
            if (parent == null && cursor.key() != startPair.key()) {
                return PathResult.failed();
            }
            cursor = parent;
        }
        Collections.reverse(macro);

        RoadNode exactGoal = this.nodeAt(goal.getX(), goal.getZ());
        if (macro.isEmpty() || macro.getLast().blockKey() != exactGoal.blockKey()) {
            macro.add(exactGoal);
        }
        if (!continuous(macro)) {
            return PathResult.failed();
        }
        return new PathResult(List.copyOf(macro), bestCosts.get(reached.key()));
    }

    private boolean isTraversable(Candidate candidate) {
        return candidate.waterKind == WaterKind.LAND
                || candidate.waterKind == WaterKind.RIVER
                || candidate.waterKind == WaterKind.OCEAN && this.allowOcean
                || candidate.waterKind == WaterKind.LAKE && this.allowLake;
    }

    /**
     * A macro node may legitimately be up to {@code step} blocks from its predecessor, and the
     * final exact goal can be up to {@code step * sqrt(2)} away, so the bound is doubled.
     * Anything larger indicates corrupted reconstruction rather than real geometry.
     */
    private boolean continuous(List<RoadNode> nodes) {
        long limit = 2L * this.step;
        for (int index = 1; index < nodes.size(); index++) {
            RoadNode previous = nodes.get(index - 1);
            RoadNode current = nodes.get(index);
            long dx = Math.abs((long) previous.x() - current.x());
            long dz = Math.abs((long) previous.z() - current.z());
            if (Math.max(dx, dz) > limit) {
                return false;
            }
        }
        return true;
    }

    private TerrainSample sample(int x, int z) {
        return terrain.sample(x, z);
    }

    private boolean safeSegment(Pair from, Pair to) {
        int dx = to.x - from.x;
        int dz = to.z - from.z;
        int steps = Math.max(Math.abs(dx), Math.abs(dz));
        TerrainSample previous = sample(from.x, from.z);
        int start = previous.surfaceY();
        for (int index = 1; index <= steps; index++) {
            int x = from.x + (int) Math.round((double) dx * index / steps);
            int z = from.z + (int) Math.round((double) dz * index / steps);
            TerrainSample current = sample(x, z);
            if (Math.abs(current.surfaceY() - previous.surfaceY()) > 4
                    || Math.abs(current.surfaceY() - start) > index + 2
                    || current.isWater() && !isTraversable(candidate(x, z))
                    || crossSlope(x, z, dx, dz) > 8) {
                return false;
            }
            previous = current;
        }
        return Math.abs(previous.surfaceY() - start) <= steps;
    }

    private int crossSlope(int x, int z, int dx, int dz) {
        int sideX = -Integer.signum(dz) * 2;
        int sideZ = Integer.signum(dx) * 2;
        int center = sample(x, z).surfaceY();
        return Math.max(Math.abs(sample(x + sideX, z + sideZ).surfaceY() - center),
                Math.abs(sample(x - sideX, z - sideZ).surfaceY() - center));
    }

    private int moveCost(
            Pair from,
            Candidate fromCandidate,
            Pair to,
            Candidate toCandidate
    ) {
        double horizontal = Math.hypot(to.x - from.x, to.z - from.z);
        int slope = Math.abs(toCandidate.surfaceY - fromCandidate.surfaceY);
        double gradient = slope / horizontal;
        double lateral = crossSlope(to.x, to.z, to.x - from.x, to.z - from.z) / 2.0;
        double cost = horizontal * (1 + 3 * gradient + 8 * gradient * gradient + 4 * lateral * lateral);

        if (toCandidate.waterKind != WaterKind.LAND) {
            cost += switch (toCandidate.waterKind) {
                case RIVER -> 30.0D + toCandidate.waterDepth * 2.0D;
                case LAKE -> 2_500.0D + toCandidate.waterDepth * 80.0D;
                case OCEAN -> 6_000.0D + toCandidate.waterDepth * 160.0D;
                case LAND -> 0.0D;
            };
            if (toCandidate.waterDepth > this.bridgeMaximumDepth) {
                cost += 10_000.0D + toCandidate.waterDepth * 20.0D;
            }
        }
        if (slope > 4) {
            cost += (slope - 4) * 9.0D;
        }

        long reuseCell = RoadNetworkSavedData.reuseCell(to.x, to.z, this.step);
        if (this.reuseCells.contains(reuseCell)) {
            cost *= this.reuseCostMultiplier;
        }
        if (toCandidate.surfaceY > this.terrain.maxY() - 4) {
            cost += 40.0D;
        }
        cost += this.pathNoise(to.x, to.z);
        return Math.max(1, (int) Math.round(cost));
    }

    /**
     * Small deterministic value-noise term. It prevents perfectly regular A* staircases while
     * preserving the dominant valley/slope/reuse weights.
     */
    private double pathNoise(int x, int z) {
        int scale = Math.max(8, this.step * 3);
        double sampleX = (double) x / scale;
        double sampleZ = (double) z / scale;
        int x0 = (int) Math.floor(sampleX);
        int z0 = (int) Math.floor(sampleZ);
        double tx = sampleX - x0;
        double tz = sampleZ - z0;
        double first = lerp(this.hashNoise(x0, z0), this.hashNoise(x0 + 1, z0), tx);
        double second = lerp(this.hashNoise(x0, z0 + 1), this.hashNoise(x0 + 1, z0 + 1), tx);
        return lerp(first, second, tz) * 8.0D;
    }

    private double hashNoise(int x, int z) {
        long value = this.seed;
        value ^= (long) x * 0x9E3779B97F4A7C15L;
        value ^= (long) z * 0xC2B2AE3D27D4EB4FL;
        value ^= value >>> 30;
        value *= 0xBF58476D1CE4E5B9L;
        value ^= value >>> 27;
        value *= 0x94D049BB133111EBL;
        value ^= value >>> 31;
        return ((value >>> 11) * 0x1.0p-53) * 2.0D - 1.0D;
    }

    private static double lerp(double first, double second, double amount) {
        return first + (second - first) * amount;
    }

    private RoadNode nodeAt(int x, int z) {
        Candidate candidate = this.candidate(x, z);
        return new RoadNode(
                x,
                candidate.roadY,
                z,
                candidate.bridge ? NodeKind.BRIDGE : NodeKind.SURFACE
        );
    }

    private Candidate candidate(int x, int z) {
        TerrainSample sample = sample(x, z);
        WaterKind waterKind = sample.waterDepth() <= 1
                ? WaterKind.LAND
                : this.terrain.isOcean(x, z)
                ? WaterKind.OCEAN
                : this.terrain.isRiver(x, z)
                ? WaterKind.RIVER
                : WaterKind.LAKE;
        // Water is strongly penalized by category, encouraging shoreline routes. A crossing is
        // retained only when the search cannot reasonably reach the goal by land.
        boolean bridge = waterKind != WaterKind.LAND;
        int roadY = bridge ? sample.surfaceY() : sample.surfaceY() - 1;
        return new Candidate(
                x,
                z,
                sample.surfaceY(),
                sample.waterDepth(),
                roadY,
                bridge,
                waterKind
        );
    }

    private static long heuristic(Pair first, Pair second) {
        long dx = Math.abs((long) first.x - second.x);
        long dz = Math.abs((long) first.z - second.z);
        return (long) (Math.round(Math.hypot(dx, dz)) * 0.8D);
    }

    public record PathResult(List<RoadNode> nodes, int cost) {
        public PathResult {
            nodes = List.copyOf(nodes);
            if (cost < 0) {
                throw new IllegalArgumentException("Negative path cost");
            }
        }

        /** An unsuccessful search. Callers must not persist or splice a replacement line. */
        public static PathResult failed() {
            return new PathResult(List.of(), 0);
        }

        public boolean found() {
            return !this.nodes.isEmpty();
        }
    }

    private record Candidate(
            int x,
            int z,
            int surfaceY,
            int waterDepth,
            int roadY,
            boolean bridge,
            WaterKind waterKind
    ) {
    }

    private record Pair(int x, int z) {
        private long key() {
            return RoadNode.blockKey(this.x, this.z);
        }

        private long distanceSquared(Pair other) {
            long dx = (long) this.x - other.x;
            long dz = (long) this.z - other.z;
            return dx * dx + dz * dz;
        }
    }

    private record QueueEntry(Pair pair, long estimatedTotal) {
    }
}
