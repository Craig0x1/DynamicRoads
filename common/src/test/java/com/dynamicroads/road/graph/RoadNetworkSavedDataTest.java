package com.dynamicroads.road.graph;

import com.dynamicroads.road.town.TownSnapshot;
import com.dynamicroads.road.town.TownStatus;
import com.dynamicroads.road.path.RoadPathPlanner;
import com.dynamicroads.road.path.TerrainSample;
import com.dynamicroads.road.path.TerrainSource;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class RoadNetworkSavedDataTest {
    private static final Identifier STRUCTURE = Identifier.parse("minecraft:village_plains");
    private static TownSnapshot town(String name, int x, TownStatus status) {
        return new TownSnapshot(Identifier.parse("dynamicroads:" + name), STRUCTURE,
                new BlockPos(x, 64, 0), x - 8, -8, x + 8, 8, status, List.of());
    }

    @Test void lateVillageAddsOneBranchInsteadOfTwoParallelReplacementRoads() {
        var west = town("west", 0, TownStatus.PROVISIONAL);
        var east = town("east", 600, TownStatus.CONFIRMED);
        var road = new RoadEdge(west.id(), east.id(), false, 600, List.of(new RoadNode(1, 64, 0, NodeKind.SURFACE)));
        var data = new RoadNetworkSavedData(List.of(west, east), List.of(road), 0);
        data.addOrUpdateTown(new TownSnapshot(west.id(), STRUCTURE, west.center().offset(5, 0, 0),
                -95, -80, 90, 77, TownStatus.CONFIRMED, List.of()));
        assertTrue(data.edgeKeys().contains(road.key()));
        var middle = town("middle", 240, TownStatus.CONFIRMED);
        data.addOrUpdateTown(middle);
        assertEquals(Set.of(road.key(), EdgeKey.of(west.id(), middle.id())), data.desiredNetworkEdges());
    }

    @Test void mathematicalVillageCandidatesParticipateInTheGraph() {
        var data = new RoadNetworkSavedData();
        data.addOrUpdateTown(town("one", 0, TownStatus.CONFIRMED));
        data.addOrUpdateTown(town("two", 300, TownStatus.PROVISIONAL));
        assertEquals(1, data.desiredNetworkEdges().size());
    }

    @Test void townsBeyondTheLocalGraphLimitAreStillConnected() {
        var data = new RoadNetworkSavedData();
        data.addOrUpdateTown(town("one", 0, TownStatus.CONFIRMED));
        data.addOrUpdateTown(town("two", 9000, TownStatus.CONFIRMED));
        var desired = data.desiredNetworkEdges();
        assertEquals(1, desired.size());
        var edge = desired.iterator().next();
        var planned = RoadPathPlanner.plan(
                11L,
                data.town(edge.first()).orElseThrow(),
                data.town(edge.second()).orElseThrow(),
                null,
                Set.of(),
                false
        );
        assertNotNull(planned);
        assertTrue(RoadPathPlanner.continuous(planned.nodes(), 2));
    }

    @Test void distantClustersAreBridgedWithoutBreakingTheirLocalTrees() {
        var data = new RoadNetworkSavedData();
        for (int index = 0; index < 4; index++) {
            data.addOrUpdateTown(town("west_" + index, index * 200, TownStatus.CONFIRMED));
            data.addOrUpdateTown(town("east_" + index, 10_000 + index * 200, TownStatus.CONFIRMED));
        }

        var desired = data.desiredNetworkEdges();
        assertEquals(7, desired.size(),
                "two connected four-town trees need three edges each plus one component bridge");
        assertEquals(1, connectedComponentCount(data, desired));
    }

    @Test void everyDesiredTownEdgePlansAcrossDifficultTerrain() {
        var data = new RoadNetworkSavedData();
        data.addOrUpdateTown(town("one", 0, TownStatus.CONFIRMED));
        data.addOrUpdateTown(town("two", 600, TownStatus.CONFIRMED));
        data.addOrUpdateTown(town("three", 1200, TownStatus.CONFIRMED));
        TerrainSource terrain = new TerrainSource() {
            @Override
            public TerrainSample sample(int x, int z) {
                int surface = 68 + Math.floorMod(x * 3 + z * 5, 9);
                return new TerrainSample(surface, surface);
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

        var desired = data.desiredNetworkEdges();
        assertEquals(2, desired.size());
        for (EdgeKey edge : desired) {
            var first = data.town(edge.first()).orElseThrow();
            var second = data.town(edge.second()).orElseThrow();
            var planned = RoadPathPlanner.plan(7L, first, second, terrain, Set.of(), false);
            assertNotNull(planned);
            assertTrue(RoadPathPlanner.continuous(planned.nodes(), 2));
        }
    }

    @Test void processedChunksArePersistentAndInvalidatedByNewGeometry() {
        var data = new RoadNetworkSavedData();
        long chunk = new RoadNode(1, 64, 1, NodeKind.SURFACE).chunkKey();
        data.markChunkProcessed(chunk, data.revision());
        assertTrue(data.chunkProcessed(chunk));

        var edge = new RoadEdge(
                Identifier.parse("dynamicroads:one"),
                Identifier.parse("dynamicroads:two"),
                false,
                1,
                List.of(new RoadNode(1, 64, 1, NodeKind.SURFACE))
        );
        assertTrue(data.addEdge(edge));
        assertFalse(data.chunkProcessed(chunk));
    }

    @Test void bridgeInvalidatesPreviouslyPlacedNeighborButNotDistantChunks() {
        var data = new RoadNetworkSavedData();
        long neighbor = new RoadNode(8, 70, 16, NodeKind.SURFACE).chunkKey();
        long distant = new RoadNode(8, 70, 48, NodeKind.SURFACE).chunkKey();
        data.markChunkProcessed(neighbor, data.revision());
        data.markChunkProcessed(distant, data.revision());
        var deck = new RoadNode(8, 70, 15, NodeKind.BRIDGE, "taiga", 12);
        data.addEdge(new RoadEdge(Identifier.parse("dynamicroads:west"),
                Identifier.parse("dynamicroads:east"), false, 1, List.of(deck)));
        assertFalse(data.chunkProcessed(neighbor));
        assertTrue(data.chunkProcessed(distant));
        assertTrue(data.placementSnapshot().nodesForChunk(neighbor).isEmpty());
        assertTrue(data.placementSnapshot().hasPlacementNodes(neighbor));
        assertFalse(data.placementSnapshot().hasPlacementNodes(distant));
        assertEquals(List.of(deck), data.placementSnapshot().placementNodes(neighbor));
    }

    @Test void placementSnapshotUpdatesOnlyTouchedChunksWithoutLosingOldRoads() {
        var one = town("one", 0, TownStatus.CONFIRMED);
        var two = town("two", 300, TownStatus.CONFIRMED);
        var three = town("three", 600, TownStatus.CONFIRMED);
        var data = new RoadNetworkSavedData(List.of(one, two, three), List.of(), 4);
        var firstNode = new RoadNode(10, 64, 10, NodeKind.SURFACE);
        var secondNode = new RoadNode(100, 64, 100, NodeKind.SURFACE);
        data.addEdge(new RoadEdge(one.id(), two.id(), false, 1, List.of(firstNode)));
        var snapshot = data.placementSnapshot();
        data.markChunkProcessed(firstNode.chunkKey(), snapshot.revision());

        data.addEdge(new RoadEdge(
                Identifier.parse("dynamicroads:one"),
                Identifier.parse("dynamicroads:three"),
                false,
                2,
                List.of(firstNode, secondNode)
        ));
        var updated = data.placementSnapshot();
        assertFalse(snapshot.hasPlacementNodes(secondNode.chunkKey()));
        assertTrue(updated.hasPlacementNodes(secondNode.chunkKey()));
        assertTrue(updated.hasPlacementNodes(firstNode.chunkKey()));
        assertTrue(data.chunkProcessed(firstNode.chunkKey()));
        assertEquals(List.of(firstNode), data.nodesForChunk(firstNode.chunkKey()));

        assertEquals(firstNode, updated.nodeAt(firstNode.x(), firstNode.z()));
        assertEquals(secondNode, updated.nodeAt(secondNode.x(), secondNode.z()));
        assertTrue(updated.revision() > snapshot.revision());
    }

    @Test void changingRoadWidthInvalidatesProcessedChunks() {
        var data = new RoadNetworkSavedData();
        long chunk = new RoadNode(1, 64, 1, NodeKind.SURFACE).chunkKey();
        data.markChunkProcessed(chunk, data.revision());
        assertTrue(data.chunkProcessed(chunk));

        assertTrue(data.synchronizeRoadWidth(4));
        assertFalse(data.chunkProcessed(chunk));
        assertEquals(4, data.roadWidth());
        assertFalse(data.synchronizeRoadWidth(4));
        assertTrue(data.synchronizeGeometry(4, RoadNetworkSavedData.GEOMETRY_VERSION));
        assertEquals(RoadNetworkSavedData.GEOMETRY_VERSION, data.geometryVersion());
    }

    @Test void changingRouteVersionClearsOnlyGeneratedEdges() {
        var one = town("one", 0, TownStatus.CONFIRMED);
        var two = town("two", 300, TownStatus.CONFIRMED);
        var node = new RoadNode(1, 64, 1, NodeKind.SURFACE);
        var edge = new RoadEdge(one.id(), two.id(), false, 1, List.of(node));
        var data = new RoadNetworkSavedData(List.of(one, two), List.of(edge), 1);
        data.markChunkProcessed(node.chunkKey(), data.revision());

        assertTrue(data.synchronizeRouteVersion(RoadNetworkSavedData.ROUTE_VERSION));
        assertEquals(2, data.townCount());
        assertTrue(data.edgeKeys().isEmpty());
        assertFalse(data.chunkProcessed(node.chunkKey()));
        assertFalse(data.synchronizeRouteVersion(RoadNetworkSavedData.ROUTE_VERSION));
    }

    @Test void placementSnapshotKeepsEdgeOrientationAcrossDiagonalRoads() {
        var nodes = List.of(
                new RoadNode(0, 64, 0, NodeKind.SURFACE),
                new RoadNode(1, 64, 1, NodeKind.SURFACE),
                new RoadNode(2, 64, 2, NodeKind.SURFACE)
        );
        var edge = new RoadEdge(
                Identifier.parse("dynamicroads:one"),
                Identifier.parse("dynamicroads:two"),
                false,
                2,
                nodes
        );
        var snapshot = new RoadPlacementSnapshot(
                Map.of(nodes.getFirst().chunkKey(), nodes),
                List.of(),
                1L,
                List.of(edge)
        );

        var direction = snapshot.directionAt(1, 1);
        assertNotNull(direction);
        assertEquals(1, direction.dx());
        assertEquals(1, direction.dz());
    }

    @Test void nearbyTownRefinementKeepsEdgesWhileARealMoveInvalidatesThem() {
        var one = town("one", 0, TownStatus.CONFIRMED);
        var two = town("two", 300, TownStatus.CONFIRMED);
        var three = town("three", 600, TownStatus.CONFIRMED);
        var node = new RoadNode(1, 64, 1, NodeKind.SURFACE);
        var retained = new RoadEdge(two.id(), three.id(), false, 1, List.of(node));
        var replaced = new RoadEdge(one.id(), two.id(), false, 1, List.of(node));
        var data = new RoadNetworkSavedData(List.of(one, two, three), List.of(retained, replaced), 0);
        data.addOrUpdateTown(new TownSnapshot(one.id(), STRUCTURE, one.center().offset(1, 0, 0),
                one.minX(), one.minZ(), one.maxX(), one.maxZ(), one.status(), List.of()));
        assertTrue(data.edgeKeys().contains(replaced.key()),
                "a prediction-to-confirmation refinement must not duplicate an existing trail");
        assertTrue(data.edgeKeys().contains(retained.key()));
        assertFalse(data.addEdge(replaced));
        assertEquals(1, data.nodesForChunk(node.chunkKey()).size());

        data.addOrUpdateTown(new TownSnapshot(one.id(), STRUCTURE, one.center().offset(50, 0, 0),
                42, one.minZ(), one.maxX() + 50, one.maxZ(), one.status(), List.of()));
        assertFalse(data.edgeKeys().contains(replaced.key()),
                "a materially moved town still invalidates its old geometry");
        assertTrue(data.addEdge(replaced));
    }

    private static int connectedComponentCount(
            RoadNetworkSavedData data,
            Set<com.dynamicroads.road.graph.EdgeKey> edges
    ) {
        var towns = data.townsSnapshot();
        var parent = new java.util.HashMap<Identifier, Identifier>();
        for (var town : towns) {
            parent.put(town.id(), town.id());
        }
        for (var edge : edges) {
            Identifier first = root(parent, edge.first());
            Identifier second = root(parent, edge.second());
            parent.put(first, second);
        }
        return (int) towns.stream()
                .map(town -> root(parent, town.id()))
                .distinct()
                .count();
    }

    private static Identifier root(
            java.util.Map<Identifier, Identifier> parent,
            Identifier value
    ) {
        Identifier cursor = value;
        while (!parent.get(cursor).equals(cursor)) {
            cursor = parent.get(cursor);
        }
        return cursor;
    }
}
