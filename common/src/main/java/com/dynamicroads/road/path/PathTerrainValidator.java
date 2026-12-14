package com.dynamicroads.road.path;

import com.dynamicroads.road.graph.NodeKind;
import com.dynamicroads.road.graph.RoadNode;

import java.util.List;
import java.util.Objects;

/**
 * Final agreement check between a planned centerline and the sampled terrain.
 *
 * <p>The macro search and the town planners each prove their own portion, but Catmull-Rom
 * densification runs afterwards: rounding and overshoot can lift a node off a slope, bury it in a
 * hillside, or stretch a bridge across water deeper than the deck can be supported in. Nothing
 * downstream re-samples the terrain, so an unchecked seam would be persisted and built. This class
 * is the single place that rejects such a route; callers must fail the edge rather than repair it.
 *
 * <p>Town nodes follow the structure's own floor rather than the noise surface, so they are exempt
 * from surface agreement and from the vertical-step limit at the town boundary. Horizontal
 * continuity still applies to them.
 */
public final class PathTerrainValidator {
    /** Largest change in deck height between consecutive non-town nodes. */
    public static final int MAX_VERTICAL_STEP = 4;
    /**
     * Drift tolerated before a land node counts as buried or floating. Spline samples are rounded
     * between sampled control points, so a few blocks of disagreement is normal; this bound is
     * meant to catch a route that left the terrain entirely, not to demand exactness.
     */
    public static final int MAX_BURIED_DEPTH = 4;
    public static final int MAX_FLOATING_HEIGHT = 4;

    private PathTerrainValidator() {
    }

    public enum Violation {
        NONE,
        EMPTY,
        DISCONNECTED,
        VERTICAL_GAP,
        OUT_OF_WORLD,
        SURFACE_ON_WATER,
        BURIED_SURFACE,
        FLOATING_SURFACE,
        UNBUILDABLE_BRIDGE
    }

    /**
     * @param path            the inspected centerline, unmodified
     * @param violation       the first rule that failed, or {@link Violation#NONE}
     * @param index           index of the offending node, or {@code -1}
     * @param bridgesOverLand bridges whose sampled column is dry; accepted, but reported because
     *                        they render as plank ramps rather than water crossings
     */
    public record Result(
            List<RoadNode> path,
            Violation violation,
            int index,
            int bridgesOverLand
    ) {
        public Result {
            path = path == null ? List.of() : List.copyOf(path);
        }

        public boolean valid() {
            return this.violation == Violation.NONE;
        }
    }

    /**
     * @param nodes             centerline to inspect
     * @param terrain           sampler the route was planned against; {@code null} fails the check
     * @param maxHorizontalStep largest allowed gap between consecutive nodes on either axis
     * @param maxBridgeDepth    deepest water a bridge deck may span
     */
    public static Result validate(
            List<RoadNode> nodes,
            TerrainSource terrain,
            int maxHorizontalStep,
            int maxBridgeDepth
    ) {
        if (nodes == null || nodes.size() < 2 || terrain == null || maxHorizontalStep < 0) {
            return new Result(nodes, Violation.EMPTY, -1, 0);
        }

        // World bounds first: a node outside the build range is meaningless terrain-wise and would
        // otherwise be reported as whichever geometric rule happened to trip first.
        for (int index = 0; index < nodes.size(); index++) {
            if (nodes.get(index) == null) {
                return new Result(nodes, Violation.EMPTY, index, 0);
            }
            RoadNode node = nodes.get(index);
            if (node.y() < terrain.minY() || node.y() >= terrain.maxY()) {
                return new Result(nodes, Violation.OUT_OF_WORLD, index, 0);
            }
        }

        for (int index = 1; index < nodes.size(); index++) {
            RoadNode previous = nodes.get(index - 1);
            RoadNode current = nodes.get(index);
            long dx = Math.abs((long) previous.x() - current.x());
            long dz = Math.abs((long) previous.z() - current.z());
            if (Math.max(dx, dz) > maxHorizontalStep) {
                return new Result(nodes, Violation.DISCONNECTED, index, 0);
            }
            if (isTown(previous) || isTown(current)) {
                continue;
            }
            if (Math.abs((long) previous.y() - current.y()) > MAX_VERTICAL_STEP) {
                return new Result(nodes, Violation.VERTICAL_GAP, index, 0);
            }
        }

        int bridgesOverLand = 0;
        for (int index = 0; index < nodes.size(); index++) {
            RoadNode node = nodes.get(index);
            if (isTown(node)) {
                continue;
            }

            TerrainSample sample = terrain.sample(node.x(), node.z());
            if (node.isBridge()) {
                if (sample.waterDepth() > maxBridgeDepth) {
                    return new Result(nodes, Violation.UNBUILDABLE_BRIDGE, index, bridgesOverLand);
                }
                if (!sample.isWater()) {
                    bridgesOverLand++;
                }
                continue;
            }

            if (sample.isWater()) {
                // A deck labelled as surface ground over water would be an underwater road.
                return new Result(nodes, Violation.SURFACE_ON_WATER, index, bridgesOverLand);
            }
            int expectedY = sample.surfaceY() - 1;
            if (node.y() < expectedY - MAX_BURIED_DEPTH) {
                return new Result(nodes, Violation.BURIED_SURFACE, index, bridgesOverLand);
            }
            if (node.y() > expectedY + MAX_FLOATING_HEIGHT) {
                return new Result(nodes, Violation.FLOATING_SURFACE, index, bridgesOverLand);
            }
        }

        return new Result(nodes, Violation.NONE, -1, bridgesOverLand);
    }

    private static boolean isTown(RoadNode node) {
        return node.kind() == NodeKind.TOWN_CENTER || node.kind() == NodeKind.TOWN_STREET;
    }
}
