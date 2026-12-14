package com.dynamicroads.road.path;

import com.dynamicroads.road.graph.NodeKind;
import com.dynamicroads.road.graph.RoadNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Terrain agreement is the last line of defence before an edge is persisted: the macro search
 * samples noise, but Catmull-Rom smoothing runs afterwards and can push the centerline into a
 * hill, into water, or onto an unbuildable deep-water span.
 */
class PathTerrainValidatorTest {
    private static final int STEP = 2;
    private static final int LAND_SURFACE = 64;
    private static final int LAND_DECK = LAND_SURFACE - 1;
    private static final int BRIDGE_DEPTH_LIMIT = 10;

    private static RoadNode node(int x, int y, int z) {
        return new RoadNode(x, y, z, NodeKind.SURFACE);
    }

    private static RoadNode bridge(int x, int y, int z) {
        return new RoadNode(x, y, z, NodeKind.BRIDGE);
    }

    private static List<RoadNode> chain(int startX, int y, int z, int count) {
        List<RoadNode> nodes = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            nodes.add(node(startX + index, y, z));
        }
        return nodes;
    }

    @Test
    void flatLandAtTheSampledRoadHeightIsAccepted() {
        var terrain = FakeTerrain.flat(LAND_SURFACE);
        var result = PathTerrainValidator.validate(chain(0, LAND_DECK, 0, 8), terrain, STEP, BRIDGE_DEPTH_LIMIT);
        assertTrue(result.valid(), "a centerline on the sampled ground must pass");
        assertEquals(PathTerrainValidator.Violation.NONE, result.violation());
        assertEquals(0, result.bridgesOverLand());
    }

    @Test
    void emptyOrUnsamplableRoutesAreRejected() {
        var terrain = FakeTerrain.flat(LAND_SURFACE);
        assertEquals(PathTerrainValidator.Violation.EMPTY,
                PathTerrainValidator.validate(List.of(), terrain, STEP, BRIDGE_DEPTH_LIMIT).violation());
        assertEquals(PathTerrainValidator.Violation.EMPTY,
                PathTerrainValidator.validate(null, terrain, STEP, BRIDGE_DEPTH_LIMIT).violation());
        assertEquals(PathTerrainValidator.Violation.EMPTY,
                PathTerrainValidator.validate(List.of(node(0, LAND_DECK, 0)), terrain, STEP, BRIDGE_DEPTH_LIMIT)
                        .violation());
        assertEquals(PathTerrainValidator.Violation.EMPTY,
                PathTerrainValidator.validate(chain(0, LAND_DECK, 0, 4), null, STEP, BRIDGE_DEPTH_LIMIT).violation());
    }

    @Test
    void horizontalGapLargerThanTheAllowedStepIsRejected() {
        var terrain = FakeTerrain.flat(LAND_SURFACE);
        List<RoadNode> nodes = List.of(node(0, LAND_DECK, 0), node(3, LAND_DECK, 0));
        var result = PathTerrainValidator.validate(nodes, terrain, STEP, BRIDGE_DEPTH_LIMIT);
        assertEquals(PathTerrainValidator.Violation.DISCONNECTED, result.violation());
        assertEquals(1, result.index(), "the gap is reported at the node that breaks continuity");
        assertTrue(PathTerrainValidator.validate(nodes, terrain, 3, BRIDGE_DEPTH_LIMIT).valid());
    }

    @Test
    void verticalCliffJumpIsRejected() {
        var terrain = FakeTerrain.flat(LAND_SURFACE);
        List<RoadNode> nodes = List.of(
                node(0, LAND_DECK, 0),
                node(1, LAND_DECK + PathTerrainValidator.MAX_VERTICAL_STEP + 1, 0)
        );
        assertEquals(PathTerrainValidator.Violation.VERTICAL_GAP,
                PathTerrainValidator.validate(nodes, terrain, STEP, BRIDGE_DEPTH_LIMIT).violation());

        List<RoadNode> atLimit = List.of(
                node(0, LAND_DECK, 0),
                node(1, LAND_DECK + PathTerrainValidator.MAX_VERTICAL_STEP, 0)
        );
        assertEquals(PathTerrainValidator.Violation.NONE,
                PathTerrainValidator.validate(atLimit, terrain, STEP, BRIDGE_DEPTH_LIMIT).violation());
    }

    @Test
    void nodesOutsideTheBuildRangeAreRejected() {
        var terrain = FakeTerrain.of((x, z) -> LAND_SURFACE, (x, z) -> LAND_SURFACE, -64, 320);
        assertEquals(PathTerrainValidator.Violation.OUT_OF_WORLD,
                PathTerrainValidator.validate(List.of(node(0, LAND_DECK, 0), node(1, 400, 0)),
                        terrain, 1, PathTerrainValidator.MAX_VERTICAL_STEP).violation());
        assertEquals(PathTerrainValidator.Violation.OUT_OF_WORLD,
                PathTerrainValidator.validate(List.of(node(0, -70, 0), node(1, LAND_DECK, 0)),
                        terrain, STEP, BRIDGE_DEPTH_LIMIT).violation());
    }

    @Test
    void bridgeDeeperThanTheConfiguredMaximumIsRejected() {
        // The first column is dry bank, the second drops forty blocks to the river bed.
        var terrain = FakeTerrain.of(
                (x, z) -> 70,
                (x, z) -> x == 0 ? 69 : 30
        );
        List<RoadNode> nodes = List.of(bridge(0, 70, 0), bridge(1, 70, 0));
        var result = PathTerrainValidator.validate(nodes, terrain, STEP, BRIDGE_DEPTH_LIMIT);
        assertEquals(PathTerrainValidator.Violation.UNBUILDABLE_BRIDGE, result.violation());
        assertEquals(1, result.index());
        assertEquals(1, result.bridgesOverLand(), "the dry bank node is counted before the failure");
        assertTrue(PathTerrainValidator.validate(nodes, terrain, STEP, 40).valid());
    }

    @Test
    void surfaceFlagOnWaterIsRejectedAsAnUnderwaterRoad() {
        var water = FakeTerrain.of((x, z) -> 70, (x, z) -> 66);
        List<RoadNode> nodes = List.of(node(0, 70, 0), node(1, 70, 0));
        assertEquals(PathTerrainValidator.Violation.SURFACE_ON_WATER,
                PathTerrainValidator.validate(nodes, water, STEP, BRIDGE_DEPTH_LIMIT).violation());
        assertTrue(PathTerrainValidator.validate(
                List.of(bridge(0, 70, 0), bridge(1, 70, 0)), water, STEP, BRIDGE_DEPTH_LIMIT).valid());
    }

    @Test
    void bridgeOverLandIsAcceptedButCounted() {
        var land = FakeTerrain.flat(LAND_SURFACE);
        var plankRamp = List.of(bridge(0, LAND_DECK, 0), bridge(1, LAND_DECK, 0));
        var result = PathTerrainValidator.validate(plankRamp, land, STEP, BRIDGE_DEPTH_LIMIT);
        assertTrue(result.valid(), "a smoothed bank node may legitimately become a plank ramp");
        assertEquals(2, result.bridgesOverLand());
    }

    @Test
    void buriedSurfaceNodesAreRejected() {
        var terrain = FakeTerrain.flat(LAND_SURFACE);
        int bottom = LAND_DECK - PathTerrainValidator.MAX_BURIED_DEPTH - 1;
        var buried = List.of(
                node(0, LAND_DECK, 0),
                node(1, LAND_DECK - PathTerrainValidator.MAX_VERTICAL_STEP, 0),
                node(2, bottom, 0)
        );
        assertEquals(PathTerrainValidator.Violation.BURIED_SURFACE,
                PathTerrainValidator.validate(buried, terrain, STEP, BRIDGE_DEPTH_LIMIT).violation());
    }

    @Test
    void floatingSurfaceNodesAreRejected() {
        var terrain = FakeTerrain.flat(LAND_SURFACE);
        int top = LAND_DECK + PathTerrainValidator.MAX_FLOATING_HEIGHT + 1;
        var floating = List.of(
                node(0, LAND_DECK, 0),
                node(1, LAND_DECK + PathTerrainValidator.MAX_VERTICAL_STEP, 0),
                node(2, top, 0)
        );
        assertEquals(PathTerrainValidator.Violation.FLOATING_SURFACE,
                PathTerrainValidator.validate(floating, terrain, STEP, BRIDGE_DEPTH_LIMIT).violation());

        // Within tolerance, spline rounding is accepted.
        var rounded = List.of(
                node(0, LAND_DECK + PathTerrainValidator.MAX_FLOATING_HEIGHT, 0),
                node(1, LAND_DECK, 0),
                node(2, LAND_DECK - PathTerrainValidator.MAX_BURIED_DEPTH, 0)
        );
        assertTrue(PathTerrainValidator.validate(rounded, terrain,
                STEP, BRIDGE_DEPTH_LIMIT).valid());
    }

    @Test
    void townNodesAreExemptFromSurfaceAgreement() {
        var terrain = FakeTerrain.flat(LAND_SURFACE);
        var townNodes = List.of(
                new RoadNode(0, 64, 0, NodeKind.TOWN_CENTER),
                new RoadNode(1, 64, 0, NodeKind.TOWN_STREET)
        );
        assertTrue(PathTerrainValidator.validate(townNodes, terrain, STEP, BRIDGE_DEPTH_LIMIT).valid());
    }
}
