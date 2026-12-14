package com.dynamicroads.road.path;

import com.dynamicroads.road.RoadConfig;
import com.dynamicroads.road.graph.NodeKind;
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

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end guard: the whole joined edge—town entry, smoothed macro line and reversed exit—must
 * agree with the terrain before it is handed back for persistence.
 */
class RoadPathTerrainAgreementTest {
    private static final int LOCAL_STEP = 2;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static TownSnapshot town(String id, BlockPos center, int halfWidth) {
        return new TownSnapshot(
                Identifier.fromNamespaceAndPath("dynamicroads", id),
                Identifier.fromNamespaceAndPath("minecraft", "village_plains"),
                center,
                center.getX() - halfWidth,
                center.getZ() - halfWidth,
                center.getX() + halfWidth,
                center.getZ() + halfWidth,
                TownStatus.CONFIRMED,
                List.of()
        );
    }

    @Test
    void flatBaselineProducesACompleteConnectedEdge() {
        var first = town("first", new BlockPos(0, 64, 0), 8);
        var second = town("second", new BlockPos(240, 64, 0), 8);
        var terrain = FakeTerrain.flat(64);

        var edge = RoadPathPlanner.plan(7L, first, second, terrain, Set.of(), false);

        assertNotNull(edge, "a flat, unobstructed pair of towns must connect");
        assertTrue(edge.nodes().size() >= 2);
        // The town stubs route on the wider local lattice, so the joined edge is continuous at
        // that step; the macro portion was already narrowed to one block inside the planner.
        assertTrue(RoadPathPlanner.continuous(edge.nodes(), LOCAL_STEP),
                "a persisted edge must never contain a gap");
        assertEquals(first.id(), edge.fromTown());
        assertEquals(second.id(), edge.toTown());
        assertFalse(edge.loop());
        assertTrue(edge.cost() > 0);
        assertEquals(first.center().getX(), edge.nodes().getFirst().x());
        assertEquals(second.center().getX(), edge.nodes().getLast().x());
        assertEquals(NodeKind.TOWN_CENTER, edge.nodes().getFirst().kind());
        assertEquals(NodeKind.TOWN_CENTER, edge.nodes().getLast().kind());
        assertEquals(PathTerrainValidator.Violation.NONE,
                PathTerrainValidator.validate(
                        edge.nodes(),
                        terrain,
                        LOCAL_STEP,
                        RoadConfig.get().bridgeMaximumDepth
                ).violation());
    }

    @Test
    void oceanWiderThanTheConfiguredLimitIsNotBridged() {
        // A 240-block open-ocean crossing is intentionally rejected. The graph retries only after
        // discovering land on the other side, and never leaves a bridge stub in the water.
        var first = town("island_a", new BlockPos(0, 64, 0), 8);
        var second = town("island_b", new BlockPos(240, 64, 0), 8);
        var terrain = FakeTerrain.of((x, z) -> 40, (x, z) -> 10);

        var edge = RoadPathPlanner.plan(7L, first, second, terrain, Set.of(), false);
        assertNull(edge);
    }

    @Test
    void shallowRiverIsCrossedWhenWithinTheBridgeLimit() {
        // A narrow north/south river down the middle: the east/west road crosses it once.
        var first = town("north_bank", new BlockPos(0, 64, 0), 8);
        var second = town("south_bank", new BlockPos(240, 64, 0), 8);
        TerrainSource terrain = new TerrainSource() {
            @Override
            public TerrainSample sample(int x, int z) {
                return Math.abs(x - 120) <= 3
                        ? new TerrainSample(62, 58)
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
            public boolean isRiver(int x, int z) {
                return Math.abs(x - 120) <= 3;
            }
        };

        var edge = RoadPathPlanner.plan(11L, first, second, terrain, Set.of(), false);

        assertNotNull(edge, "a fordable river must not fail the whole edge");
        assertTrue(RoadPathPlanner.continuous(edge.nodes(), LOCAL_STEP));
    }

    @Test
    void nullTerrainUsesTerrainIndependentFallback() {
        var first = town("no_terrain_a", new BlockPos(0, 64, 0), 8);
        var second = town("no_terrain_b", new BlockPos(240, 64, 0), 8);
        var edge = RoadPathPlanner.plan(7L, first, second, null, Set.of(), false);
        assertNotNull(edge);
        assertTrue(RoadPathPlanner.continuous(edge.nodes(), LOCAL_STEP));
    }

    @Test
    void blockedTownStillReceivesAConnectivityRoute() {
        var blocked = new TownSnapshot(
                Identifier.fromNamespaceAndPath("dynamicroads", "blocked"),
                Identifier.fromNamespaceAndPath("minecraft", "village_plains"),
                new BlockPos(0, 64, 0),
                -8, -8, 8, 8,
                TownStatus.CONFIRMED,
                List.of(new ProtectedBox(-40, 32, -40, 40, 96, 40))
        );
        var open = town("open", new BlockPos(240, 64, 0), 8);
        var edge = RoadPathPlanner.plan(7L, blocked, open, FakeTerrain.flat(64), Set.of(), false);
        assertNotNull(edge);
        assertTrue(RoadPathPlanner.continuous(edge.nodes(), LOCAL_STEP));
    }
}
