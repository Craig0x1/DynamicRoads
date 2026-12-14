package com.dynamicroads.road.path;

import com.dynamicroads.road.RoadConfig;
import com.dynamicroads.road.graph.NodeKind;
import com.dynamicroads.road.graph.RoadNode;
import com.dynamicroads.road.town.ProtectedBox;
import com.dynamicroads.road.town.TownSnapshot;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Routes from a town center to an exterior road connection while treating building pieces as
 * occupied rectangles. The inter-town path therefore enters and leaves through opposite sides.
 */
public final class TownLocalPathPlanner {
    private static final int STEP = 1;

    private TownLocalPathPlanner() {
    }

    public static List<RoadNode> centerToExit(TownSnapshot town, BlockPos destination) {
        return centerToExit(town, destination, Set.of());
    }

    public static List<RoadNode> centerToExit(
            TownSnapshot town,
            BlockPos destination,
            Set<Long> reuseCells
    ) {
        BlockPos center = town.center();
        BlockPos exit = chooseExit(town, destination, reuseCells);
        List<RoadNode> routed = route(town, center, exit);
        if (valid(routed, center, exit)) {
            return routed;
        }
        List<RoadNode> fallback = fallbackAroundTown(town, center, exit);
        return valid(fallback, center, exit) ? fallback : List.of();
    }

    /**
     * Connectivity fallback for unusual modded towns whose building pieces leave no local A*
     * opening. Block placement still protects generated buildings; the route itself is always
     * continuous and reaches the exterior.
     */
    public static List<RoadNode> emergencyCenterToExit(TownSnapshot town, BlockPos destination) {
        return emergencyCenterToExit(town, destination, Set.of());
    }

    public static List<RoadNode> emergencyCenterToExit(
            TownSnapshot town,
            BlockPos destination,
            Set<Long> reuseCells
    ) {
        BlockPos center = town.center();
        BlockPos exit = chooseExit(town, destination, reuseCells);
        List<RoadNode> nodes = new ArrayList<>();
        nodes.add(new RoadNode(center.getX(), center.getY(), center.getZ(), NodeKind.TOWN_CENTER));
        Point cursor = new Point(center.getX(), center.getZ());
        cursor = appendLine(nodes, cursor, new Point(exit.getX(), center.getZ()), center.getY());
        appendLine(nodes, cursor, new Point(exit.getX(), exit.getZ()), center.getY());
        return List.copyOf(nodes);
    }

    /**
     * True when a local route starts at the town center, reaches the chosen exit, and never
     * jumps more than one lattice step. Anything else must not be spliced onto a macro route.
     */
    private static boolean valid(List<RoadNode> nodes, BlockPos center, BlockPos exit) {
        if (nodes == null || nodes.size() < 2) {
            return false;
        }
        RoadNode start = nodes.getFirst();
        if (start.x() != center.getX() || start.z() != center.getZ()) {
            return false;
        }
        RoadNode last = nodes.getLast();
        if (Math.max(Math.abs(last.x() - exit.getX()), Math.abs(last.z() - exit.getZ())) > STEP) {
            return false;
        }
        for (int index = 1; index < nodes.size(); index++) {
            RoadNode previous = nodes.get(index - 1);
            RoadNode current = nodes.get(index);
            long dx = Math.abs((long) previous.x() - current.x());
            long dz = Math.abs((long) previous.z() - current.z());
            if (Math.max(dx, dz) > STEP) {
                return false;
            }
        }
        return true;
    }

    private static BlockPos chooseExit(
            TownSnapshot town,
            BlockPos destination,
            Set<Long> reuseCells
    ) {
        BlockPos center = town.center();
        int dx = destination.getX() - center.getX();
        int dz = destination.getZ() - center.getZ();
        int margin = 5;
        int primaryX;
        int primaryZ;
        boolean horizontal;

        if (Math.abs(dx) >= Math.abs(dz)) {
            horizontal = true;
            primaryX = dx >= 0 ? town.maxX() + margin : town.minX() - margin;
            double ratio = Math.abs(dx) == 0 ? 0.0D : (double) dz / Math.abs(dx);
            primaryZ = center.getZ() + (int) Math.round(
                    clamp(ratio, -1.0D, 1.0D) * Math.min(town.depth() / 2.0D, 18.0D)
            );
        } else {
            horizontal = false;
            primaryZ = dz >= 0 ? town.maxZ() + margin : town.minZ() - margin;
            double ratio = Math.abs(dz) == 0 ? 0.0D : (double) dx / Math.abs(dz);
            primaryX = center.getX() + (int) Math.round(
                    clamp(ratio, -1.0D, 1.0D) * Math.min(town.width() / 2.0D, 18.0D)
            );
        }

        BlockPos best = new BlockPos(primaryX, center.getY(), primaryZ);
        int bestScore = Integer.MAX_VALUE;
        int step = Math.max(8, RoadConfig.get().roadWidth * 2);
        int[] offsets = {0, step, -step, step * 2, -step * 2};
        for (int offset : offsets) {
            int x = horizontal ? primaryX : primaryX + offset;
            int z = horizontal ? primaryZ + offset : primaryZ;
            if (horizontal) {
                z = clamp(z, town.minZ() + 2, town.maxZ() - 2);
            } else {
                x = clamp(x, town.minX() + 2, town.maxX() - 2);
            }
            int directionalCost = horizontal
                    ? Math.abs(z - primaryZ)
                    : Math.abs(x - primaryX);
            int reused = reusedCellsNear(x, z, reuseCells);
            int score = reused * 1_000 + directionalCost;
            if (score < bestScore) {
                best = new BlockPos(x, center.getY(), z);
                bestScore = score;
            }
        }
        return best;
    }

    private static int reusedCellsNear(int x, int z, Set<Long> reuseCells) {
        if (reuseCells == null || reuseCells.isEmpty()) {
            return 0;
        }
        int step = RoadConfig.get().macroStepBlocks;
        int cellX = Math.floorDiv(x, step);
        int cellZ = Math.floorDiv(z, step);
        return reuseCells.contains(RoadNode.blockKey(cellX, cellZ)) ? 1 : 0;
    }

    private static List<RoadNode> route(TownSnapshot town, BlockPos start, BlockPos goal) {
        int minX = town.minX() - 12;
        int minZ = town.minZ() - 12;
        int maxX = town.maxX() + 12;
        int maxZ = town.maxZ() + 12;
        Set<Long> closed = new HashSet<>();
        Map<Long, Integer> costs = new HashMap<>();
        Map<Long, Point> parents = new HashMap<>();
        PriorityQueue<QueueEntry> open = new PriorityQueue<>(
                Comparator.comparingInt(QueueEntry::priority)
                        .thenComparingInt(entry -> entry.point().x)
                        .thenComparingInt(entry -> entry.point().z)
        );

        Point startPoint = new Point(start.getX(), start.getZ());
        Point goalPoint = new Point(goal.getX(), goal.getZ());
        costs.put(pointKey(startPoint), 0);
        open.add(new QueueEntry(startPoint, heuristic(startPoint, goalPoint)));
        int expansions = 0;

        while (!open.isEmpty() && expansions++ < 25_000) {
            Point current = open.poll().point();
            long currentKey = pointKey(current);
            if (!closed.add(currentKey)) {
                continue;
            }
            if (current.manhattan(goalPoint) <= STEP) {
                return reconstructTownPath(parents, current, goal, start, town.center().getY());
            }

            for (int[] delta : new int[][]{{STEP, 0}, {-STEP, 0}, {0, STEP}, {0, -STEP}}) {
                Point next = new Point(current.x + delta[0], current.z + delta[1]);
                if (next.x < minX || next.x > maxX || next.z < minZ || next.z > maxZ) {
                    continue;
                }
                if (blocked(town, next.x, next.z)) {
                    continue;
                }

                long nextKey = pointKey(next);
                if (closed.contains(nextKey)) {
                    continue;
                }
                int nextCost = costs.get(currentKey) + STEP;
                if (nextCost >= costs.getOrDefault(nextKey, Integer.MAX_VALUE)) {
                    continue;
                }
                costs.put(nextKey, nextCost);
                parents.put(nextKey, current);
                open.add(new QueueEntry(next, nextCost + heuristic(next, goalPoint)));
            }
        }
        return List.of();
    }

    private static List<RoadNode> reconstructTownPath(
            Map<Long, Point> parents,
            Point reached,
            BlockPos goal,
            BlockPos start,
            int y
    ) {
        List<Point> reversed = new ArrayList<>();
        Point cursor = reached;
        while (cursor != null) {
            reversed.add(cursor);
            cursor = parents.get(pointKey(cursor));
        }
        Collections.reverse(reversed);

        List<RoadNode> nodes = new ArrayList<>();
        nodes.add(new RoadNode(start.getX(), y, start.getZ(), NodeKind.TOWN_CENTER));
        for (Point point : reversed) {
            if (point.x == start.getX() && point.z == start.getZ()) {
                continue;
            }
            nodes.add(new RoadNode(point.x, y, point.z, NodeKind.TOWN_STREET));
        }
        nodes.add(new RoadNode(goal.getX(), y, goal.getZ(), NodeKind.TOWN_STREET));
        return List.copyOf(deduplicate(nodes));
    }

    private static boolean blocked(TownSnapshot town, int x, int z) {
        return ProtectedBox.blocked(town.buildings(), x, town.center().getY(), z, 1);
    }

    private static int heuristic(Point first, Point second) {
        return first.manhattan(second);
    }

    private static long pointKey(Point point) {
        return RoadNode.blockKey(point.x, point.z);
    }

    private static List<RoadNode> deduplicate(List<RoadNode> input) {
        Map<Long, RoadNode> unique = new LinkedHashMap<>();
        for (RoadNode node : input) {
            unique.putIfAbsent(node.blockKey(), node);
        }
        return new ArrayList<>(unique.values());
    }

    private static List<RoadNode> fallbackAroundTown(TownSnapshot town, BlockPos start, BlockPos goal) {
        int margin = 7;
        int west = town.minX() - margin;
        int east = town.maxX() + margin;
        int north = town.minZ() - margin;
        int south = town.maxZ() + margin;
        List<List<Point>> candidates = List.of(
                List.of(new Point(start.getX(), north), new Point(goal.getX(), north)),
                List.of(new Point(start.getX(), south), new Point(goal.getX(), south)),
                List.of(new Point(west, start.getZ()), new Point(west, goal.getZ())),
                List.of(new Point(east, start.getZ()), new Point(east, goal.getZ()))
        );

        List<Point> selected = candidates.stream()
                .filter(route -> routeClear(town, start, goal, route))
                .min(Comparator.comparingInt(route -> fallbackLength(start, goal, route)))
                .orElse(List.of());
        // No clear way around the town means no safe local exit. Emitting center-to-exit
        // directly would draw a road through the blocking pieces.
        if (selected.isEmpty()) {
            return List.of();
        }
        List<RoadNode> output = new ArrayList<>();
        output.add(new RoadNode(start.getX(), start.getY(), start.getZ(), NodeKind.TOWN_CENTER));

        Point cursor = new Point(start.getX(), start.getZ());
        for (Point waypoint : new Point[]{
                selected.get(0),
                selected.get(1),
                new Point(goal.getX(), goal.getZ())
        }) {
            cursor = appendLine(output, cursor, waypoint, start.getY());
        }
        return List.copyOf(deduplicate(output));
    }

    private static boolean routeClear(
            TownSnapshot town,
            BlockPos start,
            BlockPos goal,
            List<Point> route
    ) {
        Point cursor = new Point(start.getX(), start.getZ());
        for (Point waypoint : route) {
            if (!lineClear(town, cursor, waypoint, start.getY())) {
                return false;
            }
            cursor = waypoint;
        }
        return lineClear(town, cursor, new Point(goal.getX(), goal.getZ()), start.getY());
    }

    private static boolean lineClear(TownSnapshot town, Point from, Point to, int y) {
        int x = from.x;
        int z = from.z;
        while (x != to.x || z != to.z) {
            if (x != to.x) {
                x += Integer.compare(to.x, x);
            } else {
                z += Integer.compare(to.z, z);
            }
            if (ProtectedBox.blocked(town.buildings(), x, y, z, 1)) {
                return false;
            }
        }
        return true;
    }

    private static Point appendLine(List<RoadNode> output, Point from, Point to, int y) {
        int x = from.x;
        int z = from.z;
        while (x != to.x || z != to.z) {
            if (x != to.x) {
                x += Integer.compare(to.x, x);
            } else {
                z += Integer.compare(to.z, z);
            }
            output.add(new RoadNode(x, y, z, NodeKind.TOWN_STREET));
        }
        return to;
    }

    private static int fallbackLength(BlockPos start, BlockPos goal, List<Point> route) {
        int length = Math.abs(route.get(0).x - start.getX()) + Math.abs(route.get(0).z - start.getZ());
        length += Math.abs(route.get(1).x - route.get(0).x) + Math.abs(route.get(1).z - route.get(0).z);
        length += Math.abs(goal.getX() - route.get(1).x) + Math.abs(goal.getZ() - route.get(1).z);
        return length;
    }

    private static double clamp(double value, double minimum, double maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private static int clamp(int value, int minimum, int maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private record Point(int x, int z) {
        private int manhattan(Point other) {
            return Math.abs(this.x - other.x) + Math.abs(this.z - other.z);
        }
    }

    private record QueueEntry(Point point, int priority) {
    }
}
