package com.dynamicroads.road.path;

import com.dynamicroads.road.graph.NodeKind;
import com.dynamicroads.road.graph.RoadEdge;
import com.dynamicroads.road.graph.RoadNode;
import com.dynamicroads.road.town.ProtectedBox;
import com.dynamicroads.road.town.TownSnapshot;
import com.dynamicroads.road.town.TownStatus;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Guards the failure paths: a failed search must report failure (or an empty local route)
 * rather than emit a straight line, and every accepted route must stay connected.
 */
class RoadPathPlannerTest {
    @Test void parallelApproachesShareTheSameBridgeButDistinctDetoursStaySeparate() {
        var town = Identifier.parse("dynamicroads:town");
        var main = java.util.stream.IntStream.range(0, 140).mapToObj(index -> new RoadNode(index, 65, 0,
                index >= 35 && index <= 70 ? NodeKind.BRIDGE : NodeKind.SURFACE)).toList();
        var existing = new RoadEdge(Identifier.parse("dynamicroads:west"), town, false, 140, main.reversed());
        for (int deviation : new int[]{14, 35}) {
            var branch = java.util.stream.IntStream.range(0, 140).mapToObj(index -> new RoadNode(index, 65,
                    Math.min(deviation, Math.min(index, Math.abs(100 - index))), main.get(index).kind())).toList();
            var planned = new RoadEdge(Identifier.parse("dynamicroads:east"), town, false, 140, branch.reversed());
            var result = RoadPathPlanner.shareApproaches(planned, List.of(existing));
            assertTrue(RoadPathPlanner.continuous(result.nodes(), 1));
            assertEquals(planned.nodes().getFirst(), result.nodes().getFirst());
            if (deviation == 35) assertSame(planned, result);
            else assertEquals(main.subList(0, 95), result.nodes().reversed().subList(0, 95));
        }
    }

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static TownSnapshot town(String id, BlockPos center, int halfWidth, List<ProtectedBox> buildings) {
        return new TownSnapshot(
                Identifier.fromNamespaceAndPath("dynamicroads", id),
                Identifier.fromNamespaceAndPath("minecraft", "village_plains"),
                center,
                center.getX() - halfWidth,
                center.getZ() - halfWidth,
                center.getX() + halfWidth,
                center.getZ() + halfWidth,
                TownStatus.CONFIRMED,
                buildings
        );
    }

    @Test
    void noiseCacheIsScopedToOneRoute() {
        var source = FakeTerrain.flat(70);
        var route = RouteTerrain.cached(source);
        route.sample(-4, 5);
        RouteTerrain.cached(route).sample(-4, 5);
        assertEquals(1, source.sampleCount());
        RouteTerrain.cached(source).sample(-4, 5);
        assertEquals(2, source.sampleCount());
    }

    @Test
    void matchingRimsAtOneHundredBlocksProduceOneLevelViaduct() {
        java.util.function.IntBinaryOperator heights = (x, z) -> x <= 10 ? 80 : x < 110 ? 29 : 81;
        var route = FastWaterRoutePlanner.plan(new BlockPos(0, 80, 0), new BlockPos(120, 81, 0),
                FakeTerrain.of(heights, heights));
        var bridge = route.stream().filter(RoadNode::isBridge).toList();
        assertEquals(101, bridge.size());
        assertTrue(bridge.stream().allMatch(node -> node.y() == 80));
    }

    @Test
    void mismatchedRimsAndExcessiveWidthsCannotBeJumped() {
        for (int far : new int[]{40, 111}) {
            java.util.function.IntBinaryOperator heights = (x, z) -> x <= 10 ? 80
                    : x < far ? 29 : far == 40 ? 87 : 80;
            var route = FastWaterRoutePlanner.plan(new BlockPos(0, 80, 0), new BlockPos(120, 80, 0),
                    FakeTerrain.of(heights, heights));
            assertTrue(route.isEmpty());
        }
    }

    @Test
    void finiteCliffIsContouredRatherThanExcavated() {
        java.util.function.IntBinaryOperator heights = (x, z) ->
                x >= 16 && x <= 30 && Math.abs(z) < 10 ? 108 : 64;
        var route = FastWaterRoutePlanner.plan(new BlockPos(0, 64, 0), new BlockPos(48, 64, 0),
                FakeTerrain.of(heights, heights));
        assertTrue(route.stream().anyMatch(node -> Math.abs(node.z()) >= 10));
        assertTrue(route.stream().allMatch(node -> heights.applyAsInt(node.x(), node.z()) == 64));
    }

    @Test
    void bridgeContextIsSampledOnTheFinalAxis() {
        TerrainSource terrain = new TerrainSource() {
            public TerrainSample sample(int x, int z) {
                int height = x > 60 && x < 100 ? 35 : 80;
                return new TerrainSample(height, height);
            }

            public int minY() { return -64; }
            public int maxY() { return 320; }
            public String biomeAt(int x, int y, int z) { return x < 80 ? "desert" : "badlands"; }
        };
        var edge = RoadPathPlanner.plan(1, openTown("a", new BlockPos(0, 80, 0)),
                openTown("b", new BlockPos(160, 80, 0)), terrain, Set.of(), false);
        assertNotNull(edge);
        var span = edge.nodes().stream().filter(RoadNode::isBridge).toList();
        assertEquals(41, span.size());
        assertEquals("desert", span.getFirst().biome());
        assertEquals("badlands", span.getLast().biome());
        assertEquals(44, span.get(20).clearance());
    }

    @Test
    void floodedVillageGatesUseTheNearestDryBanksInBothDirections() {
        var terrain = FakeTerrain.of((x, z) -> 70, (x, z) -> x >= 10 && x <= 30 ? 60 : 70);
        var first = openTown("first", new BlockPos(0, 70, 0));
        var second = openTown("second", new BlockPos(120, 70, 0));
        for (boolean reverse : new boolean[]{false, true}) {
            var edge = RoadPathPlanner.plan(1, reverse ? second : first, reverse ? first : second,
                    terrain, Set.of(), false);
            assertNotNull(edge);
            assertTrue(RoadPathPlanner.continuous(edge.nodes(), 1));
            assertEquals(23, edge.nodes().stream().filter(RoadNode::isBridge).count());
        }
    }

    @Test
    void entirelyFloodedPreferredExitFindsAnotherBank() {
        var terrain = FakeTerrain.of((x, z) -> 64, (x, z) -> Math.abs(z) <= 2 && x < 24 ? 60 : 64);
        var first = openTown("first", new BlockPos(0, 62, 0));
        var second = openTown("second", new BlockPos(120, 64, 0));
        var edge = RoadPathPlanner.plan(1, first, second, terrain, Set.of(), false);
        assertNotNull(edge);
        assertTrue(RoadPathPlanner.continuous(edge.nodes(), 1));
        assertTrue(edge.nodes().getFirst().isBridge());
        assertTrue(edge.nodes().getFirst().y() >= 65);
    }

    @Test
    void sparseDetourAvoidsLongCliffWithoutFullGridSearch() {
        java.util.function.IntBinaryOperator heights = (x, z) ->
                x >= 220 && x <= 240 && Math.abs(z) < 16 ? 110 : 70;
        var terrain = FakeTerrain.of(heights, heights);
        var edge = RoadPathPlanner.plan(1, openTown("first", new BlockPos(0, 70, 0)),
                openTown("second", new BlockPos(500, 70, 0)), terrain, Set.of(), false);
        assertNotNull(edge);
        assertTrue(RoadPathPlanner.continuous(edge.nodes(), 1));
        assertTrue(edge.nodes().stream().allMatch(node -> heights.applyAsInt(node.x(), node.z()) == 70));
        assertTrue(terrain.sampleCount() < 4000);
    }

    @Test
    void villageWaterIsClassifiedForEveryColumnBeforePlacement() {
        var terrain = FakeTerrain.of((x, z) -> 70, (x, z) -> x >= 3 && x <= 25 ? 50 : 70);
        var edge = RoadPathPlanner.plan(1, town("a", new BlockPos(0, 70, 0), 36, List.of()),
                openTown("b", new BlockPos(180, 70, 0)), terrain, Set.of(), false);
        assertNotNull(edge);
        assertTrue(RoadPathPlanner.continuous(edge.nodes(), 1));
        assertEquals(23, edge.nodes().stream().filter(RoadNode::isBridge).count());
        var emergency = TownLocalPathPlanner.emergencyCenterToExit(
                openTown("c", new BlockPos(0, 70, 0)), new BlockPos(120, 70, 0));
        assertTrue(RoadPathPlanner.continuous(emergency, 1));
    }

    private static TownSnapshot openTown(String id, BlockPos center) {
        return town(id, center, 8, List.of());
    }

    /** A protected box enclosing the entire local search corridor. */
    private static TownSnapshot enclosedTown(String id, BlockPos center) {
        return town(id, center, 8, List.of(new ProtectedBox(
                center.getX() - 40,
                center.getY() - 32,
                center.getZ() - 40,
                center.getX() + 40,
                center.getY() + 32,
                center.getZ() + 40
        )));
    }

    @Test
    void blockedTownProducesNoLocalRouteInsteadOfAStraightLine() {
        var town = enclosedTown("blocked", new BlockPos(0, 64, 0));
        var route = TownLocalPathPlanner.centerToExit(town, new BlockPos(300, 64, 0));
        assertTrue(route.isEmpty(), "an enclosed town must not invent a route");
    }

    @Test
    void openTownRouteStartsAtCenterEndsAtExitAndStaysConnected() {
        var town = openTown("open", new BlockPos(0, 64, 0));
        var route = TownLocalPathPlanner.centerToExit(town, new BlockPos(300, 64, 0));
        assertFalse(route.isEmpty());
        var first = route.getFirst();
        assertEquals(0, first.x());
        assertEquals(0, first.z());
        assertTrue(RoadPathPlanner.continuous(route, 2), "local nodes must not jump more than one lattice step");
        // The exit sits five blocks outside the town on the destination side.
        assertTrue(route.getLast().x() > town.maxX(), "route must reach the exterior exit");
    }

    @Test
    void enclosedTownUsesEmergencyExteriorRoute() {
        var edge = RoadPathPlanner.plan(
                1L,
                enclosedTown("blocked_a", new BlockPos(0, 64, 0)),
                openTown("open_b", new BlockPos(400, 64, 0)),
                null,
                Set.of(),
                false
        );
        assertNotNull(edge);
        assertTrue(RoadPathPlanner.continuous(edge.nodes(), 2));
    }

    @Test
    void continuityRejectsGapsAndAcceptsTouchingNodes() {
        var origin = new RoadNode(0, 64, 0, NodeKind.SURFACE);
        var diagonal = new RoadNode(1, 64, 1, NodeKind.SURFACE);
        var far = new RoadNode(3, 64, 0, NodeKind.SURFACE);
        assertTrue(RoadPathPlanner.continuous(List.of(origin, diagonal), 1));
        assertFalse(RoadPathPlanner.continuous(List.of(origin, far), 2));
        assertTrue(RoadPathPlanner.continuous(List.of(origin, far), 3));
        assertFalse(RoadPathPlanner.continuous(List.of(), 1));
        assertFalse(RoadPathPlanner.continuous(List.of(origin), -1));
    }

    @Test
    void bridgeSpanIsRebuiltAsOneStraightLevelAxis() {
        List<RoadNode> rough = List.of(
                new RoadNode(0, 70, 0, NodeKind.SURFACE),
                new RoadNode(2, 70, 1, NodeKind.SURFACE),
                new RoadNode(4, 70, 2, NodeKind.SURFACE),
                new RoadNode(5, 68, 2, NodeKind.BRIDGE),
                new RoadNode(7, 66, 2, NodeKind.BRIDGE),
                new RoadNode(8, 66, 4, NodeKind.BRIDGE),
                new RoadNode(10, 68, 5, NodeKind.BRIDGE),
                new RoadNode(12, 70, 6, NodeKind.SURFACE),
                new RoadNode(14, 70, 7, NodeKind.SURFACE)
        );

        List<RoadNode> rebuilt = RoadPathPlanner.straightenBridgeSpans(rough);

        assertTrue(RoadPathPlanner.continuous(rebuilt, 1));
        int first = -1;
        int last = -1;
        for (int index = 0; index < rebuilt.size(); index++) {
            if (rebuilt.get(index).isBridge()) {
                if (first < 0) {
                    first = index;
                } else {
                    assertTrue(last == index - 1, "bridge nodes must remain one contiguous span");
                }
                last = index;
            }
        }
        assertTrue(first >= 0 && last > first);
        RoadNode start = rebuilt.get(first);
        RoadNode end = rebuilt.get(last);
        int lastX = start.x();
        int lastZ = start.z();
        int directionX = Integer.signum(end.x() - start.x());
        int directionZ = Integer.signum(end.z() - start.z());
        for (int index = first; index <= last; index++) {
            RoadNode node = rebuilt.get(index);
            assertEquals(start.y(), node.y(), "a bridge deck must not bend vertically");
            int stepX = node.x() - lastX;
            int stepZ = node.z() - lastZ;
            assertTrue(Math.abs(stepX) <= 1 && Math.abs(stepZ) <= 1);
            assertTrue(stepX == 0 || Integer.signum(stepX) == directionX, rebuilt.toString());
            assertTrue(stepZ == 0 || Integer.signum(stepZ) == directionZ, rebuilt.toString());
            lastX = node.x();
            lastZ = node.z();
        }
    }

    @Test
    void gradualSteepDropAndOppositeRiseBecomeABridgeInsteadOfFollowingTheGully() {
        List<RoadNode> gully = new java.util.ArrayList<>();
        for (int x = 0; x <= 24; x++) {
            int y = x <= 3 ? 70 - x * 2 : x <= 15 ? 64 : Math.min(70, 64 + (x - 15) * 2);
            gully.add(new RoadNode(x, y, 0, NodeKind.SURFACE));
        }
        TerrainSource land = FakeTerrain.flat(64);

        List<RoadNode> marked = FastWaterRoutePlanner.markCanyonCrossings(gully, land);
        List<RoadNode> rebuilt = RoadPathPlanner.straightenBridgeSpans(marked, land);
        List<RoadNode> bridge = rebuilt.stream().filter(RoadNode::isBridge).toList();

        assertTrue(bridge.size() >= 10, rebuilt.toString());
        assertTrue(bridge.stream().mapToInt(RoadNode::y).distinct().count() == 1L,
                "the bridge deck must remain level across the whole dry break");
    }

    @Test
    void sustainedHillsCutOneBlockInEitherDirectionWithoutSteepeningSteps() {
        var hill = new ArrayList<RoadNode>();
        for (int index = 0; index <= 32; index++) {
            int rise = Math.clamp((index - 6) / 2, 0, 8);
            hill.add(new RoadNode(index, 70 + rise, 0, NodeKind.SURFACE));
        }
        var carved = RoadPathPlanner.smoothSurfaceGrades(hill);
        assertEquals(carved, RoadPathPlanner.smoothSurfaceGrades(hill.reversed()).reversed());
        assertEquals(73, carved.get(14).y());
        assertEquals(70, carved.get(5).y());
        assertEquals(78, carved.get(28).y());
        for (int index = 1; index < carved.size(); index++) {
            int step = carved.get(index).y() - carved.get(index - 1).y();
            assertTrue(step >= 0 && step <= 1);
        }
        hill.set(16, new RoadNode(16, 74, 0, NodeKind.BRIDGE));
        var crossing = RoadPathPlanner.smoothSurfaceGrades(hill);
        assertEquals(74, crossing.get(14).y());
        assertEquals(hill.get(16), crossing.get(16));
    }

    @Test
    void landGradeSmoothingRemovesSingleColumnDivots() {
        List<RoadNode> rough = List.of(
                new RoadNode(0, 70, 0, NodeKind.SURFACE),
                new RoadNode(1, 70, 0, NodeKind.SURFACE),
                new RoadNode(2, 64, 0, NodeKind.SURFACE),
                new RoadNode(3, 70, 0, NodeKind.SURFACE),
                new RoadNode(4, 70, 0, NodeKind.SURFACE)
        );

        List<RoadNode> smoothed = RoadPathPlanner.smoothSurfaceGrades(rough);

        assertTrue(smoothed.get(2).y() >= 69, "the isolated divot must be filled to the road grade");
        for (int index = 1; index < smoothed.size(); index++) {
            assertTrue(
                    Math.abs(smoothed.get(index).y() - smoothed.get(index - 1).y())
                            <= com.dynamicroads.road.RoadConfig.get().maximumRoadGradeBlocks
            );
        }
    }

    @Test
    void newRoadChoosesADifferentExitWhenThePrimaryExitIsAlreadyOccupied() {
        TownSnapshot town = openTown("junction", new BlockPos(0, 64, 0));
        int primaryX = town.maxX() + 5;
        int step = com.dynamicroads.road.RoadConfig.get().macroStepBlocks;
        long occupiedCell = RoadNode.blockKey(
                Math.floorDiv(primaryX, step),
                Math.floorDiv(0, step)
        );

        List<RoadNode> route = TownLocalPathPlanner.centerToExit(
                town,
                new BlockPos(400, 64, 0),
                Set.of(occupiedCell)
        );

        assertFalse(route.isEmpty());
        assertNotEquals(0, route.getLast().z(),
                "a second road must use a separate village exit instead of tracing the first");
    }

    @Test
    void narrowRiverIsDetectedOnTheFinalCenterlineAndBridgedStraight() {
        TerrainSource river = new TerrainSource() {
            @Override
            public TerrainSample sample(int x, int z) {
                return x >= 40 && x <= 54
                        ? new TerrainSample(64, 56)
                        : new TerrainSample(70, 70);
            }

            @Override
            public int minY() {
                return -64;
            }

            @Override
            public int maxY() {
                return 320;
            }

            @Override
            public boolean isRiver(int x, int z) {
                return x >= 40 && x <= 54;
            }
        };

        var route = FastWaterRoutePlanner.plan(
                new BlockPos(0, 70, 0),
                new BlockPos(90, 70, 90),
                river
        );

        assertTrue(RoadPathPlanner.continuous(route, 1));
        var bridge = route.stream().filter(RoadNode::isBridge).toList();
        assertFalse(bridge.isEmpty(), "the narrow river must not fall between coarse samples");
        RoadNode start = bridge.getFirst();
        RoadNode end = bridge.getLast();
        int axisX = end.x() - start.x();
        int axisZ = end.z() - start.z();
        for (RoadNode node : bridge) {
            assertEquals(start.y(), node.y());
            assertEquals(
                    0,
                    axisX * (node.z() - start.z()) - axisZ * (node.x() - start.x())
            );
        }
    }

    /**
     * This control sequence revisits earlier cells, which made the old globally de-duplicated
     * spline drop nodes and leave a multi-block gap in the centerline.
     */
    @Test
    void splineStaysConnectedAcrossSelfOverlappingControlPoints() {
        int[][] points = {
                {0, 0}, {-6, -6}, {-12, -12}, {-6, -18}, {-6, -24},
                {-6, -18}, {-12, -12}, {-6, -6}, {0, 0}, {6, 0}
        };
        List<RoadNode> control = java.util.Arrays.stream(points)
                .map(point -> new RoadNode(point[0], 64, point[1], NodeKind.SURFACE))
                .toList();
        List<RoadNode> smoothed = RoadPathPlanner.CatmullRomSpline.toBlockNodes(control);
        assertFalse(smoothed.isEmpty());
        assertEquals(control.getFirst().blockKey(), smoothed.getFirst().blockKey());
        assertEquals(control.getLast().blockKey(), smoothed.getLast().blockKey());
        assertTrue(RoadPathPlanner.continuous(smoothed, 1),
                "rounded spline samples must be densified into a connected chain");
    }

    @Test
    void narrowOceanGapBetweenIslandsBecomesABridge() {
        TerrainSource ocean = new TerrainSource() {
            @Override
            public TerrainSample sample(int x, int z) {
                return x >= 15 && x < 45
                        ? new TerrainSample(64, 40)
                        : new TerrainSample(64, 64);
            }

            @Override
            public int minY() {
                return -64;
            }

            @Override
            public int maxY() {
                return 320;
            }

            @Override
            public boolean isOcean(int x, int z) {
                return x >= 15 && x < 45;
            }
        };
        List<RoadNode> route = java.util.stream.IntStream.range(0, 60)
                .mapToObj(x -> new RoadNode(x, 64, 0, NodeKind.SURFACE))
                .toList();

        List<RoadNode> bridged = RoadPathPlanner.bridgeNarrowOceanGaps(route, ocean);

        for (int index = 0; index < bridged.size(); index++) {
            assertEquals(
                    index >= 13 && index < 47 ? NodeKind.BRIDGE : NodeKind.SURFACE,
                    bridged.get(index).kind(),
                    "unexpected node kind at " + index
            );
        }
    }

    @Test
    void lakeIsAvoidedWhenALandDetourExists() {
        TerrainSource terrain = new TerrainSource() {
            @Override
            public TerrainSample sample(int x, int z) {
                boolean lake = x >= 18 && x <= 42 && z >= -12 && z <= 12;
                return lake ? new TerrainSample(70, 58) : new TerrainSample(70, 70);
            }

            @Override
            public int minY() {
                return -64;
            }

            @Override
            public int maxY() {
                return 320;
            }
        };

        var result = new AStarRoadFinder(terrain, Set.of(), 17L)
                .find(new BlockPos(0, 64, 0), new BlockPos(60, 64, 0));

        assertTrue(result.found());
        assertTrue(result.nodes().stream().noneMatch(node ->
                node.x() >= 18 && node.x() <= 42 && node.z() >= -12 && node.z() <= 12
        ), "the road should follow the lake shore instead of crossing it");
    }

    @Test
    void lastResortWaterCrossingIsContinuousInsteadOfCuttingOff() {
        TerrainSource water = new TerrainSource() {
            @Override
            public TerrainSample sample(int x, int z) {
                return new TerrainSample(64, 48);
            }

            @Override
            public int minY() {
                return -64;
            }

            @Override
            public int maxY() {
                return 320;
            }
        };

        var landOnly = new AStarRoadFinder(water, Set.of(), 23L, 6, 100_000, false, false)
                .find(new BlockPos(0, 64, 0), new BlockPos(80, 64, 0));
        assertFalse(landOnly.found(), "water is avoided while a land-only route is preferred");

        var lastResort = new AStarRoadFinder(water, Set.of(), 23L, 6, 100_000, true, true)
                .find(new BlockPos(0, 64, 0), new BlockPos(80, 64, 0));
        assertTrue(lastResort.found());
        assertTrue(lastResort.nodes().stream().allMatch(RoadNode::isBridge),
                "the fallback must build continuous bridge geometry, not a land stub");
    }

    @Test
    void fastRoutePlannerDetoursAFiniteLake() {
        TerrainSource terrain = new TerrainSource() {
            @Override
            public TerrainSample sample(int x, int z) {
                boolean lake = x >= 18 && x <= 42 && z >= -12 && z <= 12;
                return lake ? new TerrainSample(70, 58) : new TerrainSample(70, 70);
            }

            @Override
            public int minY() {
                return -64;
            }

            @Override
            public int maxY() {
                return 320;
            }
        };

        var route = FastWaterRoutePlanner.plan(
                new BlockPos(0, 70, 0),
                new BlockPos(60, 70, 0),
                terrain
        );

        assertTrue(RoadPathPlanner.continuous(route, 1));
        assertTrue(route.stream().noneMatch(node ->
                node.x() >= 18 && node.x() <= 42 && node.z() >= -12 && node.z() <= 12
        ));
    }

    @Test
    void wideOceanCrossingIsRejectedInsteadOfBridged() {
        TerrainSource ocean = new TerrainSource() {
            @Override
            public TerrainSample sample(int x, int z) {
                return x >= 15 && x <= 130
                        ? new TerrainSample(64, 36)
                        : new TerrainSample(70, 70);
            }

            @Override
            public int minY() {
                return -64;
            }

            @Override
            public int maxY() {
                return 320;
            }

            @Override
            public boolean isOcean(int x, int z) {
                return x >= 15 && x <= 130;
            }
        };

        assertTrue(FastWaterRoutePlanner.plan(
                new BlockPos(0, 70, 0),
                new BlockPos(150, 70, 0),
                ocean
        ).isEmpty());
    }

    @Test
    void shortDeepCanyonBecomesAFinishedBridgeSpan() {
        TerrainSource canyon = new TerrainSource() {
            @Override
            public TerrainSample sample(int x, int z) {
                boolean ravine = x >= 14 && x <= 26;
                return ravine ? new TerrainSample(50, 50) : new TerrainSample(70, 70);
            }

            @Override
            public int minY() {
                return -64;
            }

            @Override
            public int maxY() {
                return 320;
            }
        };

        var direct = FastWaterRoutePlanner.direct(
                new BlockPos(0, 70, 0),
                new BlockPos(40, 70, 0),
                canyon,
                16
        );
        var marked = FastWaterRoutePlanner.markCanyonCrossings(direct, canyon);
        var route = FastWaterRoutePlanner.plan(
                new BlockPos(0, 70, 0),
                new BlockPos(40, 70, 0),
                canyon
        );

        assertTrue(marked.stream().anyMatch(RoadNode::isBridge), marked.toString());
        assertTrue(route.stream().anyMatch(RoadNode::isBridge), route.toString());
        assertTrue(RoadPathPlanner.continuous(route, 1));
    }
}
