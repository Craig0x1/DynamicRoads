package com.dynamicroads.road.worldgen;

import com.dynamicroads.road.RoadConfig;
import com.dynamicroads.road.graph.NodeKind;
import com.dynamicroads.road.graph.RoadEdge;
import net.minecraft.resources.Identifier;
import com.dynamicroads.road.graph.RoadNode;
import com.dynamicroads.road.graph.RoadPlacementSnapshot;
import com.dynamicroads.road.town.ProtectedBox;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignTextSlot;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RoadBlockPlacerTest {
    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** Records writes and answers reads from a mutable block map, like a loaded chunk. */
    private static final class World implements InvocationHandler {
        final Map<BlockPos, BlockState> blocks = new HashMap<>();
        final List<BlockPos> writes = new ArrayList<>();
        final Map<BlockPos, SignBlockEntity> signs = new HashMap<>();
        final LevelAccessor level;
        int surfaceHeight = 64;
        int biomeQueries;
        int surfaceQueries;
        BlockPos trackedFooting;
        int footingReads;
        RoadBlockPlacer.ChunkBounds target;

        World() {
            this.level = (LevelAccessor) Proxy.newProxyInstance(
                    LevelAccessor.class.getClassLoader(),
                    new Class<?>[]{LevelAccessor.class},
                    this
            );
        }

        World put(BlockPos pos, Block block) {
            this.blocks.put(pos, block.defaultBlockState());
            return this;
        }

        Block blockAt(BlockPos pos) {
            return this.blocks.getOrDefault(pos, Blocks.AIR.defaultBlockState()).getBlock();
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            if (target != null && args != null && args.length > 0 && args[0] instanceof BlockPos pos) {
                assertTrue(target.contains(pos.getX(), pos.getZ()), method.getName() + " " + pos);
            }
            switch (method.getName()) {
                case "getBlockState":
                    if (trackedFooting != null && trackedFooting.equals(args[0])) footingReads++;
                    return this.blocks.getOrDefault(args[0], Blocks.AIR.defaultBlockState());
                case "getBlockEntity":
                    return signs.get(args[0]);
                case "getFluidState":
                    return ((BlockState) this.blocks.getOrDefault(
                            args[0],
                            Blocks.AIR.defaultBlockState()
                    )).getFluidState();
                case "getBiome":
                    biomeQueries++;
                    return plainBiome();
                case "setBlock":
                    int flags = (int) args[2];
                    assertTrue((flags & Block.UPDATE_SUPPRESS_DROPS) != 0);
                    assertTrue((flags & Block.UPDATE_KNOWN_SHAPE) != 0);
                    if (((BlockState) args[1]).is(Blocks.SPRUCE_WALL_SIGN)) {
                        var pos = (BlockPos) args[0];
                        signs.put(pos, new SignBlockEntity(pos, (BlockState) args[1]));
                    }
                    this.blocks.put((BlockPos) args[0], (BlockState) args[1]);
                    this.writes.add((BlockPos) args[0]);
                    return true;
                case "getMinY":
                    return -64;
                case "getMaxY":
                    return 320;
                case "getHeight":
                    if (args != null && args.length > 0) surfaceQueries++;
                    return args == null || args.length == 0 ? 384 : this.surfaceHeight;
                case "isClientSide":
                    return false;
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return proxy == args[0];
                case "toString":
                    return "TestWorld";
                default:
                    return defaultValue(method.getReturnType());
            }
        }

        private static Holder<Biome> plainBiomeHolder;

        /** A real, tag-free biome holder so the palette falls through to its default branch. */
        private static Holder<Biome> plainBiome() {
            if (plainBiomeHolder == null) {
                Biome biome = new Biome.BiomeBuilder()
                        .temperature(0.8F)
                        .downfall(0.4F)
                        .hasPrecipitation(true)
                        .temperatureAdjustment(Biome.TemperatureModifier.NONE)
                        .specialEffects(new BiomeSpecialEffects.Builder()
                                .waterColor(0x3F76E4)
                                .build())
                        .mobSpawnSettings(MobSpawnSettings.EMPTY)
                        .generationSettings(BiomeGenerationSettings.EMPTY)
                        .build();
                plainBiomeHolder = Holder.direct(biome);
            }
            return plainBiomeHolder;
        }

        private static Object defaultValue(Class<?> type) {            if (!type.isPrimitive()) {
                return null;
            }
            if (type == boolean.class) {
                return false;
            }
            if (type == long.class) {
                return 0L;
            }
            if (type == float.class) {
                return 0.0F;
            }
            if (type == double.class) {
                return 0.0D;
            }
            if (type == byte.class) {
                return (byte) 0;
            }
            if (type == short.class) {
                return (short) 0;
            }
            if (type == char.class) {
                return (char) 0;
            }
            return 0;
        }
    }

    private static RoadPlacementSnapshot snapshot(List<RoadNode> nodes, List<ProtectedBox> boxes) {
        return new RoadPlacementSnapshot(Map.of(nodes.getFirst().chunkKey(), nodes), boxes, 1L);
    }

    @Test void chunkBoundsClipToTheTargetChunkOnly() {
        var origin = RoadBlockPlacer.ChunkBounds.of(ChunkPos.pack(0, 0));
        assertTrue(origin.contains(0, 0));
        assertTrue(origin.contains(15, 15));
        assertFalse(origin.contains(16, 0));
        assertFalse(origin.contains(0, -1));

        var negative = RoadBlockPlacer.ChunkBounds.of(ChunkPos.pack(-1, -1));
        assertTrue(negative.contains(-16, -16));
        assertTrue(negative.contains(-1, -1));
        assertFalse(negative.contains(0, 0));
        assertFalse(negative.contains(-17, -1));
    }

    @Test void snapshotReindexesByNodeCoordinatesAndDropsDuplicateBlocks() {
        var staleKey = ChunkPos.pack(7, 7);
        var inFirstChunk = new RoadNode(1, 64, 1, NodeKind.SURFACE);
        var inSecondChunk = new RoadNode(20, 64, 1, NodeKind.SURFACE);
        var duplicate = new RoadNode(1, 64, 1, NodeKind.BRIDGE);
        var snapshot = new RoadPlacementSnapshot(
                Map.of(staleKey, List.of(inFirstChunk, inSecondChunk, duplicate)),
                List.of(),
                1L
        );

        assertTrue(snapshot.nodesForChunk(staleKey).isEmpty());
        assertEquals(List.of(inFirstChunk), snapshot.nodesForChunk(inFirstChunk.chunkKey()));
        assertEquals(List.of(inSecondChunk), snapshot.nodesForChunk(inSecondChunk.chunkKey()));
        assertEquals(NodeKind.SURFACE, snapshot.nodeAt(1, 1).kind());
    }

    @Test void protectedBoxesAndOutOfChunkPositionsReceiveNoWrites() {
        var world = new World();
        var node = new RoadNode(2, 64, 2, NodeKind.SURFACE);
        world.put(node.pos(), Blocks.DIRT_PATH);
        world.put(new BlockPos(3, 64, 2), Blocks.DIRT_PATH);
        world.put(new BlockPos(1, 64, 2), Blocks.DIRT_PATH);
        world.put(new BlockPos(2, 64, 3), Blocks.DIRT_PATH);
        world.put(new BlockPos(2, 64, 1), Blocks.DIRT_PATH);
        var snapshot = snapshot(
                List.of(node),
                List.of(new ProtectedBox(1, 60, 1, 3, 70, 3))
        );

        assertEquals(0, RoadBlockPlacer.placeChunk(world.level, node.chunkKey(), snapshot));
        assertTrue(world.writes.isEmpty(), "protected box must block every write");
    }

    @Test void widthExpansionNeverCrossesTheChunkBorder() {
        var world = new World();
        // Node on the western edge: the -x width step lands in the neighbouring chunk.
        var node = new RoadNode(0, 64, 8, NodeKind.SURFACE);
        for (int dx = -1; dx <= 1; dx++) {
            world.put(new BlockPos(dx, 64, 8), Blocks.DIRT_PATH);
        }
        world.put(new BlockPos(0, 64, 7), Blocks.DIRT_PATH);
        world.put(new BlockPos(0, 64, 9), Blocks.DIRT_PATH);
        var snapshot = snapshot(List.of(node), List.of());

        RoadBlockPlacer.placeChunk(world.level, node.chunkKey(), snapshot);
        assertTrue(
                world.writes.stream().allMatch(pos -> pos.getX() >= 0),
                "no write may land outside the placement chunk"
        );
        assertTrue(world.writes.isEmpty(), "existing streets are already finished");
    }

    @Test void defaultRoadBrushIsFourBlocksWide() {
        int previousWidth = RoadConfig.get().roadWidth;
        RoadConfig.get().roadWidth = 4;
        try {
            var world = new World();
            var node = new RoadNode(4, 64, 8, NodeKind.SURFACE);
            var neighbor = new RoadNode(6, 64, 8, NodeKind.SURFACE);
            var snapshot = snapshot(List.of(node, neighbor), List.of());

            RoadBlockPlacer.placeChunk(world.level, node.chunkKey(), snapshot);

            for (int z = 7; z <= 10; z++) {
                BlockPos lane = new BlockPos(4, 64, z);
                assertTrue(
                        RoadPalette.isExistingStreet(world.blocks.getOrDefault(
                                lane,
                                Blocks.AIR.defaultBlockState()
                        )),
                        "expected road lane at z=" + z
                );
            }
            assertFalse(
                    RoadPalette.isExistingStreet(world.blocks.getOrDefault(
                            new BlockPos(4, 64, 6),
                            Blocks.AIR.defaultBlockState()
                    )),
                    "the brush must stop after four lanes"
            );
        } finally {
            RoadConfig.get().roadWidth = previousWidth;
        }
    }

    @Test void refusesToDestroyBuildsAndBlockEntities() {
        assertFalse(RoadBlockPlacer.canReshape(Blocks.CHEST.defaultBlockState()));
        assertFalse(RoadBlockPlacer.canReshape(Blocks.BEDROCK.defaultBlockState()));
        assertFalse(RoadBlockPlacer.canReshape(Blocks.BARRIER.defaultBlockState()));
        assertFalse(RoadBlockPlacer.canReshape(Blocks.OAK_PLANKS.defaultBlockState()));
        assertFalse(RoadBlockPlacer.canReshape(Blocks.STONE_BRICKS.defaultBlockState()));
        assertFalse(RoadBlockPlacer.canReshape(Blocks.COBBLESTONE.defaultBlockState()));
        assertTrue(RoadBlockPlacer.canReshape(Blocks.AIR.defaultBlockState()));
        assertTrue(RoadBlockPlacer.canReshape(Blocks.SHORT_GRASS.defaultBlockState()));
        assertTrue(RoadBlockPlacer.canReshape(Blocks.OAK_LEAVES.defaultBlockState()));
        // Tags are not bound in unit tests, so trunks and natural ground need explicit coverage.
        assertTrue(RoadBlockPlacer.canReshape(Blocks.OAK_LOG.defaultBlockState()));
        assertTrue(RoadBlockPlacer.canReshape(Blocks.DIRT.defaultBlockState()));
        assertTrue(RoadBlockPlacer.canReshape(Blocks.STONE.defaultBlockState()));
        assertTrue(RoadBlockPlacer.canReshape(Blocks.SAND.defaultBlockState()));
        assertTrue(RoadBlockPlacer.canReshape(Blocks.GRAVEL.defaultBlockState()));
    }

    @Test void oceanAndLakeRulesStopWhileRiverDepthChoosesFordOrBridge() {
        assertEquals(RoadBlockPlacer.WaterRule.OCEAN_STOP,
                RoadBlockPlacer.waterRule(true, true, 1, 3));
        assertEquals(RoadBlockPlacer.WaterRule.LAKE_STOP,
                RoadBlockPlacer.waterRule(false, false, 1, 3));
        assertEquals(RoadBlockPlacer.WaterRule.RIVER_FORD,
                RoadBlockPlacer.waterRule(false, true, 3, 3));
        assertEquals(RoadBlockPlacer.WaterRule.RIVER_BRIDGE,
                RoadBlockPlacer.waterRule(false, true, 4, 3));
        assertTrue(RoadBlockPlacer.canBridgeOcean(
                new RoadNode(0, 64, 0, NodeKind.BRIDGE),
                32
        ));
        assertFalse(RoadBlockPlacer.canBridgeOcean(
                new RoadNode(0, 64, 0, NodeKind.SURFACE),
                32
        ));
    }

    @Test void modularBridgeVariantsHaveDistinctSourcesAndIds() {
        var designs = BridgeDesignCatalog.all();
        assertTrue(designs.size() >= 25);
        assertEquals(
                designs.size(),
                designs.stream().map(BridgeDesignCatalog.Design::id).distinct().count()
        );
        assertEquals(
                designs.size(),
                designs.stream().map(BridgeDesignCatalog.Design::sourceAsset).distinct().count()
        );
        assertTrue(designs.stream().allMatch(design ->
                design.bayLength() > 0
                        && design.pierSpacing() > 0
                        && design.style().deck() != null
                        && design.style().edgeDeck() != null
        ));
    }

    @Test void newArchesKeepTheirProfilesInDeepCrossings() {
        for (var base : BridgeDesignCatalog.all()) {
            if (!base.form().masonry()) continue;
            var design = BridgeDesignCatalog.contextual(base, "plains", 30, true);
            assertEquals(base.form(), design.form());
            var rows = java.util.stream.IntStream.rangeClosed(0, 48)
                    .mapToObj(offset -> BridgeSection.at(42, 49, offset, 30, true, design)).toList();
            assertTrue(rows.getFirst().pier());
            assertTrue(rows.getLast().pier());
            switch (design.form()) {
                case WATCHTOWER -> assertEquals(10, rows.get(16).portalHeight());
                case TRIUMPHAL -> assertEquals(6, rows.get(24).portalHeight());
                case GRAND_SPAN -> {
                    assertTrue(rows.get(12).pier());
                    assertFalse(rows.get(24).pier());
                    assertTrue(rows.get(36).pier());
                }
                case CLOISTER -> assertTrue(rows.get(13).openSpandrel() && rows.get(13).weathered());
                case GORGE -> {
                    assertTrue(rows.get(4).openSpandrel());
                    assertFalse(rows.get(5).openSpandrel());
                    assertTrue(rows.get(4).ribDepth() > rows.get(24).ribDepth());
                }
                default -> fail(design.id());
            }
        }
    }

    @Test void aBuildOnTheRoadLineIsLeftIntact() {
        var world = new World();
        var node = new RoadNode(4, 64, 4, NodeKind.SURFACE);
        world.put(node.pos(), Blocks.CHEST);
        var snapshot = snapshot(List.of(node), List.of());

        RoadBlockPlacer.placeChunk(world.level, node.chunkKey(), snapshot);
        assertEquals(Blocks.CHEST, world.blockAt(node.pos()));
        assertFalse(world.writes.contains(node.pos()), "the chest itself is never overwritten");
    }

    @Test void groundNodesBecomeStreetAndCutThroughNaturalRock() {
        var world = new World();
        var node = new RoadNode(8, 64, 8, NodeKind.SURFACE);
        world.put(node.pos(), Blocks.DIRT_PATH);
        world.put(new BlockPos(8, 65, 8), Blocks.OAK_LOG);
        world.put(new BlockPos(8, 66, 8), Blocks.STONE);
        var snapshot = snapshot(List.of(node), List.of());

        assertTrue(RoadBlockPlacer.placeChunk(world.level, node.chunkKey(), snapshot) > 0);
        assertEquals(Blocks.DIRT_PATH, world.blockAt(node.pos()));
        assertEquals(Blocks.AIR, world.blockAt(new BlockPos(8, 65, 8)));
        assertEquals(Blocks.AIR, world.blockAt(new BlockPos(8, 66, 8)));
    }

    @Test void bridgeDeckRefusesToReplaceAForeignBlock() {
        var world = new World();
        var deck = new BlockPos(4, 64, 4);
        var node = new RoadNode(deck.getX(), deck.getY(), deck.getZ(), NodeKind.BRIDGE);
        world.put(deck, Blocks.STONE_BRICKS);
        var snapshot = snapshot(List.of(node), List.of());

        RoadBlockPlacer.placeChunk(world.level, node.chunkKey(), snapshot);
        assertEquals(Blocks.STONE_BRICKS, world.blockAt(deck));
        assertFalse(world.writes.contains(deck), "a man-made deck is never demolished");
    }

    @Test void bridgeSupportColumnStopsAtAProtectedPosition() {
        var world = new World();
        var deck = new BlockPos(4, 64, 4);
        var node = new RoadNode(deck.getX(), deck.getY(), deck.getZ(), NodeKind.BRIDGE);
        world.put(deck, Blocks.WATER);
        world.put(deck.below(), Blocks.WATER);
        world.put(deck.below(2), Blocks.WATER);
        world.put(deck.below(3), Blocks.WATER);
        // Protect the second water block down: nothing at or below it may be replaced.
        var snapshot = snapshot(
                List.of(node),
                List.of(new ProtectedBox(4, 62, 4, 4, 62, 4))
        );

        RoadBlockPlacer.placeChunk(world.level, node.chunkKey(), snapshot);
        assertFalse(world.blockAt(deck.below()) == Blocks.WATER
                        || world.blockAt(deck.below()) == Blocks.AIR,
                "the lowest pier course becomes a solid footing");
        assertEquals(Blocks.WATER, world.blockAt(deck.below(2)));
        assertEquals(Blocks.WATER, world.blockAt(deck.below(3)));
    }

    @Test void terrainAwarePlacementSnapsPersistedHeightToTheCurrentChunk() {
        var world = new World();
        world.surfaceHeight = 65;
        var node = new RoadNode(8, 120, 8, NodeKind.SURFACE);
        var expected = new BlockPos(8, 64, 8);
        world.put(expected, Blocks.DIRT);
        var snapshot = snapshot(List.of(node), List.of());

        RoadBlockPlacer.placeChunkTerrainAware(world.level, node.chunkKey(), snapshot);
        assertTrue(RoadPalette.isExistingStreet(world.blocks.get(expected)));
    }

    @Test void terrainAwareBridgeKeepsItsPlannedLevelDeckAboveWater() {
        var world = new World();
        world.surfaceHeight = 65;
        var node = new RoadNode(8, 80, 8, NodeKind.BRIDGE);
        var water = new BlockPos(8, 64, 8);
        world.put(water, Blocks.WATER);
        var snapshot = snapshot(List.of(node), List.of());

        RoadBlockPlacer.placeChunkTerrainAware(world.level, node.chunkKey(), snapshot);

        assertTrue(RoadPalette.isBridgeDeck(world.blocks.get(node.pos())),
                "the deck must stay at the straight span height rather than snap down to the water");
    }

    @Test void terrainAwareDryCanyonKeepsThePlannedBridgeDeck() {
        var world = new World();
        world.surfaceHeight = 65;
        var node = new RoadNode(8, 72, 8, NodeKind.BRIDGE);
        world.put(new BlockPos(8, 63, 8), Blocks.DIRT);
        var snapshot = snapshot(List.of(node), List.of());

        RoadBlockPlacer.placeChunkTerrainAware(world.level, node.chunkKey(), snapshot);

        assertTrue(RoadPalette.isBridgeDeck(world.blocks.get(node.pos())),
                "a dry canyon must receive the planned bridge deck");
        assertFalse(world.blockAt(new BlockPos(8, 64, 8)) == Blocks.AIR,
                "the bridge support should descend from the deck toward the canyon floor");
    }

    @Test void terrainAwarePlacementDropsThroughTreeCanopyToTheGround() {
        var world = new World();
        world.surfaceHeight = 72;
        var node = new RoadNode(8, 120, 8, NodeKind.SURFACE);
        var ground = new BlockPos(8, 66, 8);
        world.put(ground, Blocks.DIRT);
        world.put(new BlockPos(8, 70, 8), Blocks.COBBLESTONE);
        world.put(new BlockPos(8, 71, 8), Blocks.OAK_LEAVES);
        var snapshot = snapshot(List.of(node), List.of());

        RoadBlockPlacer.placeChunkTerrainAware(world.level, node.chunkKey(), snapshot);

        assertTrue(RoadPalette.isExistingStreet(world.blocks.get(ground)),
                "road must be embedded in the ground below the tree");
        assertEquals(Blocks.AIR, world.blockAt(new BlockPos(8, 68, 8)));
        assertEquals(Blocks.AIR, world.blockAt(new BlockPos(8, 70, 8)),
                "old elevated road material is removed");
        assertEquals(Blocks.OAK_LEAVES, world.blockAt(new BlockPos(8, 71, 8)),
                "the canopy above the road clearance remains intact");
        assertEquals(1, world.surfaceQueries);
    }

    @Test void deepCutRemovesBranchAndCrownButNotProtectedOrPersistentLeaves() {
        var world = new World();
        var node = new RoadNode(14, 65, 8, NodeKind.SURFACE);
        world.target = RoadBlockPlacer.ChunkBounds.of(node.chunkKey());
        world.surfaceHeight = 87;
        for (int height = 63; height <= 70; height++) world.put(new BlockPos(14, height, 8), Blocks.DIRT);
        for (int height = 71; height <= 84; height++) world.put(new BlockPos(14, height, 8), Blocks.JUNGLE_LOG);
        var crown = new BlockPos(15, 86, 8);
        world.put(crown.below(), Blocks.JUNGLE_LOG).put(crown, Blocks.JUNGLE_LEAVES);
        world.put(crown.north(), Blocks.JUNGLE_LEAVES);
        world.put(crown.above(), Blocks.SNOW).put(crown.south().above(), Blocks.SNOW);
        world.blocks.put(crown.south(), Blocks.JUNGLE_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true));
        var snapshot = snapshot(List.of(node), List.of(new ProtectedBox(15, 86, 7, 15, 86, 7)));
        RoadBlockPlacer.placeChunkTerrainAware(world.level, node.chunkKey(), snapshot);
        for (int height = 65; height <= 84; height++) assertEquals(Blocks.AIR, world.blockAt(new BlockPos(14, height, 8)));
        assertEquals(Blocks.AIR, world.blockAt(crown.below()));
        assertEquals(Blocks.AIR, world.blockAt(crown));
        assertEquals(Blocks.AIR, world.blockAt(crown.above()));
        assertEquals(Blocks.SNOW, world.blockAt(crown.south().above()));
        assertEquals(Blocks.JUNGLE_LEAVES, world.blockAt(crown.north()));
        assertEquals(Blocks.JUNGLE_LEAVES, world.blockAt(crown.south()));
    }

    @Test void bentTrunkClearsItsOffsetCrownAndSnow() {
        var world = new World();
        var node = new RoadNode(5, 65, 8, NodeKind.SURFACE);
        world.target = RoadBlockPlacer.ChunkBounds.of(node.chunkKey());
        world.surfaceHeight = 68;
        world.put(node.pos().below(), Blocks.DIRT);
        for (int height = 0; height <= 2; height++) world.put(node.pos().above(height), Blocks.ACACIA_LOG);
        for (int bend = 1; bend <= 5; bend++) world.put(node.pos().offset(bend, 2 + bend, 0), Blocks.ACACIA_LOG);
        var crown = node.pos().offset(5, 8, 0);
        world.put(crown, Blocks.ACACIA_LEAVES).put(crown.above(), Blocks.SNOW);
        world.put(crown.east(), Blocks.ACACIA_LEAVES);
        RoadBlockPlacer.placeChunkTerrainAware(world.level, node.chunkKey(), snapshot(List.of(node), List.of()));
        for (int bend = 0; bend <= 5; bend++) assertEquals(Blocks.AIR, world.blockAt(node.pos().offset(bend, 2 + bend, 0)));
        assertEquals(Blocks.AIR, world.blockAt(crown));
        assertEquals(Blocks.AIR, world.blockAt(crown.east()));
        assertEquals(Blocks.AIR, world.blockAt(crown.above()));
    }

    @Test void flowerAtClearanceLimitDoesNotLeaveAnUpperHalf() {
        var world = new World();
        var node = new RoadNode(8, 64, 8, NodeKind.SURFACE);
        world.put(node.pos(), Blocks.DIRT).put(node.pos().above(3), Blocks.SUNFLOWER)
                .put(node.pos().above(4), Blocks.SUNFLOWER);
        RoadBlockPlacer.placeChunk(world.level, node.chunkKey(), snapshot(List.of(node), List.of()));
        assertEquals(Blocks.AIR, world.blockAt(node.pos().above(3)));
        assertEquals(Blocks.AIR, world.blockAt(node.pos().above(4)));
    }

    @Test void bambooDoesNotFloatAboveTheRoadOrBridge() {
        for (var kind : List.of(NodeKind.SURFACE, NodeKind.BRIDGE)) {
            var world = new World();
            var node = new RoadNode(8, 64, 8, kind);
            for (int height = 1; height <= 16; height++) world.put(node.pos().above(height), Blocks.BAMBOO);
            RoadBlockPlacer.placeChunk(world.level, node.chunkKey(), snapshot(List.of(node), List.of()));
            for (int height = 1; height <= 16; height++) assertEquals(Blocks.AIR, world.blockAt(node.pos().above(height)));
        }
    }

    @Test void townPavingUsesNearestCenterAndStableMaterialMix() {
        var town = new BlockPos(8, 64, 8);
        var cities = List.of(town, town.east(300));
        var snapshot = new RoadPlacementSnapshot(Map.of(), List.of(), 1, List.of(), cities);
        assertEquals(town, snapshot.nearbyTown(town.east(128)));
        assertNull(snapshot.nearbyTown(town.east(129)));
        assertEquals(town.east(300), snapshot.nearbyTown(town.east(240)));
        var styles = java.util.EnumSet.noneOf(RoadStyle.class);
        for (int chunk = -32; chunk <= 32; chunk++) styles.add(RoadStyle.select("plains", town.east(chunk * 16)));
        assertTrue(styles.containsAll(List.of(RoadStyle.GRAVEL_ROAD, RoadStyle.RED_BRICK, RoadStyle.STONE_ROAD)));
        Map<Block, Integer> mix = new HashMap<>();
        for (int roll = 0; roll < 100; roll++) mix.merge(RoadStyle.RED_BRICK.mix(roll, true), 1, Integer::sum);
        assertEquals(Map.of(Blocks.BRICKS, 50, Blocks.GRANITE, 30, Blocks.COARSE_DIRT, 15, Blocks.POLISHED_GRANITE, 5), mix);
    }

    @Test void higherLaneFacesUphillAcrossChunkBoundary() {
        var low = new RoadNode(15, 64, 8, NodeKind.SURFACE);
        var high = new RoadNode(16, 65, 8, NodeKind.SURFACE);
        var nodes = List.of(low, high);
        var snapshot = new RoadPlacementSnapshot(Map.of(low.chunkKey(), List.of(low), high.chunkKey(), List.of(high)),
                List.of(), 1, List.of(crossing(nodes)));
        var world = new World();
        world.target = RoadBlockPlacer.ChunkBounds.of(high.chunkKey());
        RoadBlockPlacer.placeChunk(world.level, high.chunkKey(), snapshot);
        assertEquals(Direction.EAST, world.blocks.get(high.pos()).getValue(StairBlock.FACING));
    }

    @Test void postLightingMatchesClimateAndPaving() {
        assertEquals(RoadLighting.Design.HOOK, RoadLighting.select("snowy_taiga", RoadStyle.TAIGA).preferred());
        assertEquals(RoadLighting.Timber.BAMBOO, RoadLighting.select("bamboo_jungle", RoadStyle.BAMBOO_WALK).timber());
        assertEquals(Blocks.SANDSTONE_WALL, RoadLighting.select("desert", RoadStyle.DESERT).wall());
        assertEquals(RoadLighting.Timber.CHERRY, RoadLighting.select("cherry_grove", RoadStyle.CHERRY).timber());
        assertEquals(RoadLighting.Design.BRACKET, RoadLighting.select("plains", RoadStyle.STONE_ROAD).preferred());
        assertNotEquals(Blocks.SANDSTONE_WALL, RoadLighting.select("forest", RoadStyle.DESERT).wall());
    }

    @Test void allSixPostShapesHoldTheirLanternsInEachOrientation() {
        var ground = new BlockPos(8, 64, 8);
        for (var design : RoadLighting.Design.values()) {
            for (var direction : Direction.Plane.HORIZONTAL) {
                var world = new World().put(ground, Blocks.DIRT);
                var lighting = RoadLighting.select("plains", RoadStyle.GRAVEL_ROAD);
                var parts = lighting.build(design, ground, direction);
                world.blocks.putAll(parts);
                int lights = 0;
                for (var entry : parts.entrySet()) {
                    var state = entry.getValue();
                    if (state.is(Blocks.LANTERN)) lights++;
                    assertTrue(state.canSurvive(world.level, entry.getKey()), design + " " + state + " " + direction);
                }
                assertEquals(switch (design) {
                    case GABLE, TWIN, WAYMARKER -> 2;
                    default -> 1;
                }, lights);
            }
        }
    }

    @Test void postsThinOutAndAlternateOnBothSidesOfZero() {
        for (int distance : List.of(96, 97, 192, 193, 320, 321)) {
            int interval = distance <= 96 ? 16 : distance <= 192 ? 32 : distance <= 320 ? 64 : 128;
            int count = 0;
            for (int along = -128; along < 128; along++) {
                var node = new RoadNode(along, 65, 0, NodeKind.SURFACE);
                var snapshot = new RoadPlacementSnapshot(Map.of(), List.of(), 1L, List.of(),
                        List.of(new BlockPos(along, 150, distance)));
                int side = RoadLighting.postSide(along, RoadLighting.spacing(along, node, snapshot));
                if (side < 0) continue;
                assertEquals(-120 + count * interval, along);
                assertEquals((count + 128 / interval) % 2, side);
                count++;
            }
            assertEquals(256 / interval, count);
        }
    }

    @Test void unscheduledVergeSkipsBiomeLookups() {
        var nodes = List.of(new RoadNode(2, 65, 17, NodeKind.SURFACE), new RoadNode(3, 65, 17, NodeKind.SURFACE));
        var world = new World();
        world.target = RoadBlockPlacer.ChunkBounds.of(0L);
        RoadBlockPlacer.placeChunkTerrainAware(world.level, 0L, snapshot(nodes, List.of()));
        assertEquals(0, world.biomeQueries);
    }

    @Test void nearbyRoadsShareOnePostEvenAcrossChunksInEitherOrder() {
        for (int first : List.of(4, 15, -1)) {
            for (int gap : List.of(6, 10)) {
                var nodes = new ArrayList<RoadNode>();
                for (int verge : List.of(first, first + gap)) {
                    nodes.add(new RoadNode(8, 65, verge + 2, NodeKind.SURFACE));
                    nodes.add(new RoadNode(9, 65, verge + 2, NodeKind.SURFACE));
                }
                var snapshot = snapshot(nodes, List.of());
                long left = ChunkPos.pack(0, first >> 4);
                long right = ChunkPos.pack(0, (first + gap) >> 4);
                for (var order : List.of(List.of(left, right), List.of(right, left))) {
                    var world = new World();
                    world.surfaceHeight = 65;
                    var base = new BlockPos(8, 64, first);
                    world.put(base, Blocks.GRASS_BLOCK).put(base.south(gap), Blocks.GRASS_BLOCK);
                    for (long key : order) {
                        world.target = RoadBlockPlacer.ChunkBounds.of(key);
                        RoadBlockPlacer.placeChunkTerrainAware(world.level, key, snapshot);
                    }
                    assertEquals(Blocks.OAK_FENCE, world.blockAt(base.above()));
                    assertEquals(gap < 10 ? Blocks.AIR : Blocks.OAK_FENCE, world.blockAt(base.south(gap).above()));
                }
            }
        }
    }

    @Test void roadsidePostCanBePlacedByTheNeighborWithoutReadingTheRoadChunk() {
        var nodes = List.of(new RoadNode(8, 65, 17, NodeKind.SURFACE), new RoadNode(9, 65, 17, NodeKind.SURFACE));
        var snapshot = snapshot(nodes, List.of());
        var world = new World();
        world.target = RoadBlockPlacer.ChunkBounds.of(0L);
        world.surfaceHeight = 65;
        var ground = new BlockPos(8, 64, 15);
        world.put(ground, Blocks.GRASS_BLOCK);
        RoadBlockPlacer.placeChunkTerrainAware(world.level, 0L, snapshot);
        for (int height = 1; height <= 5; height++) {
            assertEquals(Blocks.OAK_FENCE, world.blockAt(ground.above(height)));
        }
        assertEquals(Blocks.OAK_FENCE, world.blockAt(ground.above(5).west()));
        assertEquals(Blocks.LANTERN, world.blockAt(ground.above(4).west()));
        assertEquals(7, world.writes.size());
    }

    @Test void worldgenWaymarkerInitializesBothDetachedSigns() {
        var nodes = List.of(new RoadNode(8, 65, 8, NodeKind.SURFACE), new RoadNode(9, 65, 8, NodeKind.SURFACE));
        var world = new World().put(new BlockPos(8, 64, 6), Blocks.GRASS_BLOCK);
        world.surfaceHeight = 65;
        world.target = RoadBlockPlacer.ChunkBounds.of(0L);
        var snapshot = new RoadPlacementSnapshot(Map.of(0L, nodes), List.of(), 1L, List.of(),
                List.of(new BlockPos(8, 64, 8)));
        RoadBlockPlacer.placeChunkTerrainAware(world.level, 0L, snapshot);
        assertEquals(2, world.signs.size());
        world.signs.forEach((pos, sign) -> {
            assertFalse(sign.hasLevel());
            var text = sign.getText(SignTextSlot.FRONT);
            assertTrue(text.hasGlowingText());
            assertEquals(pos.getY() == 70 ? "<-- Hwy #1" : "Hwy #2 -->", text.getMessages(false).get(1).getString());
        });
    }

    @Test void protectedPostShaftLeavesNoPartialArmsOrBase() {
        var nodes = List.of(new RoadNode(8, 65, 17, NodeKind.SURFACE), new RoadNode(9, 65, 17, NodeKind.SURFACE));
        var snapshot = snapshot(nodes, List.of(new ProtectedBox(8, 67, 15, 8, 67, 15)));
        var world = new World().put(new BlockPos(8, 64, 15), Blocks.GRASS_BLOCK);
        world.target = RoadBlockPlacer.ChunkBounds.of(0L);
        world.surfaceHeight = 65;
        RoadBlockPlacer.placeChunkTerrainAware(world.level, 0L, snapshot);
        assertTrue(world.writes.isEmpty());
    }

    @Test void roadCutsThroughSnowInsteadOfRidingOnTheSnowSurface() {
        var world = new World();
        world.surfaceHeight = 66;
        var node = new RoadNode(8, 120, 8, NodeKind.SURFACE);
        var ground = new BlockPos(8, 64, 8);
        world.put(ground, Blocks.DIRT);
        world.put(new BlockPos(8, 65, 8), Blocks.SNOW_BLOCK);
        var snapshot = snapshot(List.of(node), List.of());

        RoadBlockPlacer.placeChunkTerrainAware(world.level, node.chunkKey(), snapshot);

        assertTrue(RoadPalette.isExistingStreet(world.blockAt(ground).defaultBlockState()));
        assertEquals(Blocks.AIR, world.blockAt(new BlockPos(8, 65, 8)));
    }

    @Test void smoothedGradeCutsDownAnIsolatedTerrainSpike() {
        var world = new World();
        world.surfaceHeight = 71;
        var encodedGrade = new RoadNode(8, 67, 8, NodeKind.SURFACE);
        world.put(new BlockPos(8, 70, 8), Blocks.STONE);
        var snapshot = snapshot(List.of(encodedGrade), List.of());

        RoadBlockPlacer.placeChunkTerrainAware(world.level, encodedGrade.chunkKey(), snapshot);

        assertTrue(RoadPalette.isExistingStreet(world.blocks.get(new BlockPos(8, 66, 8))));
        assertEquals(Blocks.AIR, world.blockAt(new BlockPos(8, 70, 8)),
                "the isolated spike above the planned grade must be cut away");
    }

    @Test void existingGroundRoadIsNotLoweredDuringReprocessing() {
        var world = new World();
        world.surfaceHeight = 65;
        var node = new RoadNode(8, 120, 8, NodeKind.SURFACE);
        var road = new BlockPos(8, 64, 8);
        world.put(road, Blocks.COBBLESTONE);
        world.put(road.below(), Blocks.DIRT);
        var snapshot = snapshot(List.of(node), List.of());

        RoadBlockPlacer.placeChunkTerrainAware(world.level, node.chunkKey(), snapshot);

        assertEquals(Blocks.COBBLESTONE, world.blockAt(road));
        assertEquals(Blocks.DIRT, world.blockAt(road.below()));
    }

    @Test void bridgesSpanWaterWithRailsAndStayOffTownBoxes() {
        var world = new World();
        var deck = new BlockPos(4, 64, 4);
        var node = new RoadNode(deck.getX(), deck.getY(), deck.getZ(), NodeKind.BRIDGE);
        world.put(deck, Blocks.WATER);
        world.put(deck.north(), Blocks.WATER);
        world.put(deck.south(), Blocks.WATER);
        world.put(deck.east(), Blocks.WATER);
        world.put(deck.west(), Blocks.WATER);
        world.put(deck.below(), Blocks.WATER);
        var snapshot = snapshot(
                List.of(node),
                List.of(new ProtectedBox(4, 63, 5, 4, 65, 5))
        );

        RoadBlockPlacer.placeChunk(world.level, node.chunkKey(), snapshot);
        assertTrue(RoadPalette.isBridgeDeck(world.blocks.get(deck)));
        assertBridgeRail(world.blockAt(deck.north().above()).defaultBlockState());
        assertBridgeRail(world.blockAt(deck.east().above()).defaultBlockState());
        assertBridgeRail(world.blockAt(deck.west().above()).defaultBlockState());
        assertEquals(Blocks.AIR, world.blockAt(deck.south().above()),
                "protected rail position untouched");
        assertFalse(world.blockAt(deck.below()) == Blocks.WATER
                || world.blockAt(deck.below()) == Blocks.AIR);
    }

    @Test void bridgeBuildsUnderdeckBeamsPiersAndSteppedArchRibs() {
        var world = new World();
        List<RoadNode> nodes = new java.util.ArrayList<>();
        for (int x = 2; x <= 20; x++) {
            nodes.add(new RoadNode(x, 64, 4, NodeKind.BRIDGE));
            world.put(new BlockPos(x, 64, 4), Blocks.WATER);
        }
        var design = BridgeDesignCatalog.select(nodes.getFirst().blockKey(), nodes.size());
        int supportX = 2 + design.pierSpacing();
        if (supportX > 20) {
            supportX = 2;
        }
        world.put(new BlockPos(supportX, 59, 4), Blocks.BEDROCK);
        var snapshot = snapshot(nodes, List.of());

        RoadBlockPlacer.placeChunk(world.level, nodes.getFirst().chunkKey(), snapshot);
        assertFalse(world.blockAt(new BlockPos(4, 63, 4)) == Blocks.WATER
                        || world.blockAt(new BlockPos(4, 63, 4)) == Blocks.AIR,
                "the deck has a structural cross-beam underneath it");
        assertFalse(world.blockAt(new BlockPos(supportX, 63, 4)) == Blocks.WATER
                        || world.blockAt(new BlockPos(supportX, 63, 4)) == Blocks.AIR,
                "the pier rises from the seabed to the deck");
        assertFalse(world.blockAt(new BlockPos(supportX, 60, 4)) == Blocks.WATER
                        || world.blockAt(new BlockPos(supportX, 60, 4)) == Blocks.AIR,
                "the pier finishes on a wider footing");
        assertBridgeRail(world.blockAt(new BlockPos(5, 65, 2)).defaultBlockState());
        for (int side = 3; side <= 5; side++) assertEquals(Blocks.AIR, world.blockAt(new BlockPos(5, 65, side)));
    }

    @Test void diagonalBridgeTangentDoesNotFlipTheWidthBrush() {
        var tangent = RoadBlockPlacer.dominantDirection(2, 1);
        assertEquals(1, tangent.dx());
        assertEquals(1, tangent.dz());
        var perpendicular = tangent.perpendicular();
        assertEquals(-1, perpendicular.dx());
        assertEquals(1, perpendicular.dz());
    }

    private static RoadEdge crossing(List<RoadNode> nodes) {
        return new RoadEdge(Identifier.fromNamespaceAndPath("dynamicroads", "west"),
                Identifier.fromNamespaceAndPath("dynamicroads", "east"), false, nodes.size(), nodes);
    }

    @Test void sparseVillageBridgeReplaysAsAContinuousCoveredSpan() {
        List<RoadNode> sparse = new ArrayList<>();
        for (int index = 0; index < 26; index++) {
            sparse.add(new RoadNode(-834 - index * 2, 70, -508, NodeKind.BRIDGE,
                    index >= 7 && index < 19 ? "river" : "plains", 30));
        }
        var edge = crossing(sparse);
        var centers = List.of(new BlockPos(-828, 70, -508));
        var loaded = new RoadPlacementSnapshot(Map.of(0L, sparse), List.of(), 10, List.of(edge), centers);
        var incremental = new RoadPlacementSnapshot(Map.of(), List.of(), 9, List.of(), centers)
                .withAddedEdge(edge, 10);
        assertEquals(26, edge.nodes().size());
        World world = new World();
        for (int x = -884; x <= -834; x++) {
            for (int z = -512; z <= -505; z++) {
                world.put(new BlockPos(x, 39, z), Blocks.STONE);
                if (x % 2 == 0) world.put(new BlockPos(x, 74, z), Blocks.CHISELED_STONE_BRICKS);
            }
        }
        for (int chunkX = -56; chunkX <= -53; chunkX++) {
            long key = ChunkPos.pack(chunkX, -32);
            world.target = RoadBlockPlacer.ChunkBounds.of(key);
            RoadBlockPlacer.placeChunkTerrainAware(world.level, key, loaded);
        }
        for (int x = -884; x <= -834; x++) {
            var run = loaded.bridgeRunAt(x, -508);
            assertEquals(run, incremental.bridgeRunAt(x, -508));
            assertEquals(51, run.length());
            assertEquals(26, run.designLength());
            assertEquals(-834 - x, run.fromStart());
            for (int z = -511; z <= -506; z++) {
                BlockPos deck = new BlockPos(x, 70, z);
                assertTrue(RoadPalette.isBridgeDeck(world.blocks.get(deck)));
                assertNotEquals(Blocks.AIR, world.blockAt(deck.below()));
                assertEquals(Blocks.CHISELED_STONE_BRICKS, world.blockAt(deck.above(4)));
                assertEquals(Blocks.CHISELED_STONE_BRICKS, world.blockAt(deck.above(5)));
                if (z == -511 || z == -506) assertNotEquals(Blocks.AIR, world.blockAt(deck.above()));
            }
        }
    }

    @Test void diagonalHillsideHasNoCheckerboardHolesOrShoulderIntrusions() {
        List<RoadNode> nodes = new ArrayList<>();
        for (int index = 4; index <= 27; index++) {
            nodes.add(new RoadNode(index, 65, index, NodeKind.SURFACE));
        }
        var snapshot = new RoadPlacementSnapshot(Map.of(0L, nodes), List.of(), 1, List.of(crossing(nodes)));
        var world = new World();
        world.surfaceHeight = 66;
        for (int x = 0; x < 32; x++) {
            for (int z = 0; z < 32; z++) {
                int ground = 64 + Math.clamp(z - x, -2, 1);
                for (int y = 61; y <= ground; y++) world.put(new BlockPos(x, y, z), Blocks.DIRT);
            }
        }
        for (int chunkX = 1; chunkX >= 0; chunkX--) {
            for (int chunkZ = 0; chunkZ <= 1; chunkZ++) {
                long key = ChunkPos.pack(chunkX, chunkZ);
                world.target = RoadBlockPlacer.ChunkBounds.of(key);
                RoadBlockPlacer.placeChunkTerrainAware(world.level, key, snapshot);
            }
        }
        for (int x = 6; x <= 25; x++) {
            for (int z = x - 2; z <= x + 2; z++) {
                BlockPos pos = new BlockPos(x, 64, z);
                assertTrue(RoadPalette.isExistingStreet(world.blockAt(pos).defaultBlockState()), pos.toString());
                assertNotEquals(Blocks.AIR, world.blockAt(pos.below()));
                assertEquals(Blocks.AIR, world.blockAt(pos.above()), pos.toString());
            }
        }
    }

    @Test void allDesignsAssembleAcrossBothChunkAxesWithoutNeighborReads() {
        int width = RoadConfig.get().roadWidth + 2;
        int minimum = RoadBlockPlacer.minimumLateralOffset(width);
        int maximum = RoadBlockPlacer.maximumLateralOffset(width);
        for (var design : BridgeDesignCatalog.all()) {
            int start = -32;
            while (!BridgeDesignCatalog.select(RoadNode.blockKey(start, 15), 33).equals(design)) {
                assertTrue(++start < 1024);
            }
            List<RoadNode> nodes = new ArrayList<>();
            World world = new World();
            for (int index = 0; index < 33; index++) {
                RoadNode node = new RoadNode(start + index, 80, 15, NodeKind.BRIDGE, "", 6);
                nodes.add(node);
                for (int side = minimum - 1; side <= maximum + 1; side++) {
                    world.put(node.pos().offset(0, -140, side), Blocks.STONE);
                }
            }
            var snapshot = new RoadPlacementSnapshot(Map.of(), List.of(), 0, List.of(),
                    List.of(nodes.getFirst().pos())).withAddedEdge(crossing(nodes), 1);
            world.trackedFooting = nodes.getFirst().pos().below(140);
            for (int chunkX = start >> 4; chunkX <= (start + 32) >> 4; chunkX++) {
                for (int chunkZ = 1; chunkZ >= 0; chunkZ--) {
                    long key = ChunkPos.pack(chunkX, chunkZ);
                    world.target = RoadBlockPlacer.ChunkBounds.of(key);
                    RoadBlockPlacer.placeChunkTerrainAware(world.level, key, snapshot);
                }
            }
            for (RoadNode node : nodes) {
                for (int side = minimum; side <= maximum; side++) {
                    BlockPos deck = node.pos().offset(0, 0, side);
                    assertTrue(RoadPalette.isBridgeDeck(world.blocks.get(deck)), design.id());
                    assertNotEquals(Blocks.AIR, world.blockAt(deck.below()), design.id());
                    if (side == minimum || side == maximum) {
                        assertNotEquals(Blocks.AIR, world.blockAt(deck.above()), design.id());
                    } else if (design.form().masonry()) {
                        for (int height = 1; height <= 3; height++) {
                            assertEquals(Blocks.AIR, world.blockAt(deck.above(height)), design.id());
                        }
                    }
                }
            }
            if (design.form() == BridgeDesignCatalog.Form.TRIUMPHAL || design.form() == BridgeDesignCatalog.Form.WATCHTOWER) {
                assertNotEquals(Blocks.AIR, world.blockAt(nodes.get(16).pos().above(5)), design.id());
            }
            for (int depth = 1; depth < 140; depth++) {
                assertNotEquals(Blocks.AIR, world.blockAt(nodes.getFirst().pos().below(depth)), design.id());
            }
            assertEquals(1, world.footingReads, design.id());
        }
    }

    @Test void mixedBanksDoNotCarryDesertMaterialsIntoForest() {
        var nodes = java.util.stream.IntStream.rangeClosed(-16, 16)
                .mapToObj(index -> new RoadNode(index, 70, 0, NodeKind.BRIDGE,
                        index == 16 ? "forest" : "desert", 12)).toList();
        var snapshot = new RoadPlacementSnapshot(Map.of(0L, nodes), List.of(), 1, List.of(crossing(nodes)), List.of());
        assertEquals("", snapshot.bridgeRunAt(0, 0).biome());
    }

    @Test void indexedDiagonalUsesOneAxisAndTheNearestTown() {
        var nodes = java.util.stream.IntStream.rangeClosed(-16, 16)
                .mapToObj(index -> new RoadNode(index, 70, index, NodeKind.BRIDGE,
                        index == 0 ? "river" : "taiga", 12)).toList();
        var edge = crossing(nodes);
        for (int distance : new int[]{128, 129}) {
            var snapshot = new RoadPlacementSnapshot(Map.of(0L, nodes), List.of(), 1, List.of(edge),
                    List.of(new BlockPos(500, 80, 0), new BlockPos(distance, 80, 0)));
            var run = snapshot.bridgeRunAt(0, 0);
            assertEquals(distance == 128, run.civic());
            assertEquals("taiga", run.biome());
            assertEquals(0, run.axis().dz());
            var world = new World();
            for (int chunkX = -1; chunkX <= 1; chunkX++) {
                for (int chunkZ = -2; chunkZ <= 1; chunkZ++) {
                    RoadBlockPlacer.placeChunk(world.level, ChunkPos.pack(chunkX, chunkZ), snapshot);
                }
            }
            for (var node : nodes) {
                assertEquals(Blocks.SPRUCE_PLANKS, world.blockAt(node.pos()));
                assertEquals(run.civic(), world.blockAt(node.pos().south(2)) == Blocks.SPRUCE_PLANKS);
                int rail = run.civic() ? 3 : 2;
                assertNotEquals(Blocks.AIR, world.blockAt(node.pos().south(rail).above()));
                if (!node.equals(nodes.getLast())) {
                    assertNotEquals(Blocks.AIR, world.blockAt(node.pos().south(rail + 1).above()));
                }
            }
        }
    }

    @Test void sideEntryHasAnOpenRailAndLevelBankInBothDirections() {
        var nodes = new ArrayList<RoadNode>();
        for (int x = 4; x <= 15; x++) nodes.add(new RoadNode(x, 66, 13, NodeKind.BRIDGE));
        for (int z = 14; z <= 20; z++) nodes.add(new RoadNode(15, 65, z, NodeKind.SURFACE));
        for (var route : List.of(nodes, nodes.reversed())) {
            var snapshot = new RoadPlacementSnapshot(Map.of(0L, route), List.of(), 1, List.of(crossing(route)));
            var world = new World();
            world.surfaceHeight = 65;
            for (int z = 16; z <= 20; z++) world.put(new BlockPos(15, 64, z), Blocks.DIRT);
            for (long key : List.of(ChunkPos.pack(0, 1), 0L)) {
                world.target = RoadBlockPlacer.ChunkBounds.of(key);
                RoadBlockPlacer.placeChunkTerrainAware(world.level, key, snapshot);
            }
            assertEquals(Blocks.AIR, world.blockAt(new BlockPos(15, 67, 15)));
            assertNotEquals(Blocks.AIR, world.blockAt(new BlockPos(11, 67, 15)));
            for (int z = 13; z <= 16; z++) assertNotEquals(Blocks.AIR, world.blockAt(new BlockPos(15, 66, z)));
        }
    }

    @Test void diagonalShouldersDoNotSkipAlternatingColumns() {
        var nodes = new ArrayList<RoadNode>();
        for (int index = 2; index <= 13; index++) nodes.add(new RoadNode(index, 65, index, NodeKind.SURFACE));
        var snapshot = new RoadPlacementSnapshot(Map.of(0L, nodes), List.of(), 1, List.of(crossing(nodes)));
        var world = new World();
        world.surfaceHeight = 61;
        for (int index = 3; index <= 10; index++) {
            for (int delta = 3; delta <= 4; delta++) world.put(new BlockPos(index + delta, 60, index), Blocks.DIRT);
        }
        RoadBlockPlacer.placeChunkTerrainAware(world.level, 0L, snapshot);
        for (int index = 3; index <= 10; index++) {
            assertNotEquals(Blocks.AIR, world.blockAt(new BlockPos(index + 3, 63, index)));
            assertNotEquals(Blocks.AIR, world.blockAt(new BlockPos(index + 4, 62, index)));
        }
    }

    @Test void shouldersStepIntoFillsAndCutsEvenWithTheCenterInAnotherChunk() {
        var nodes = List.of(new RoadNode(6, 65, 13, NodeKind.SURFACE),
                new RoadNode(7, 65, 13, NodeKind.SURFACE));
        var snapshot = new RoadPlacementSnapshot(Map.of(0L, nodes), List.of(), 1, List.of(crossing(nodes)));
        for (int sign : new int[]{-1, 1}) {
            World world = new World();
            world.surfaceHeight = 65 + sign * 4;
            long key = ChunkPos.pack(0, 1);
            world.target = RoadBlockPlacer.ChunkBounds.of(key);
            for (int distance = 1; distance <= 3; distance++) {
                for (int height = 59; height < world.surfaceHeight; height++) {
                    world.put(new BlockPos(6, height, 15 + distance), Blocks.DIRT);
                }
            }
            RoadBlockPlacer.placeChunkTerrainAware(world.level, key, snapshot);
            for (int distance = 1; distance <= 3; distance++) {
                BlockPos top = new BlockPos(6, 64 + sign * distance, 15 + distance);
                assertNotEquals(Blocks.AIR, world.blockAt(top));
                assertEquals(Blocks.AIR, world.blockAt(top.above()));
                assertNotEquals(Blocks.AIR, world.blockAt(top.below()));
            }
        }
    }

    @Test void catalogFallbackCannotIntroduceSandstoneOutsideAridBiomes() {
        for (var design : BridgeDesignCatalog.all()) {
            for (String biome : List.of("", "beach", "river", "ocean", "savanna", "forest", "plains", "snowy_beach", "taiga")) {
                var style = BridgeDesignCatalog.contextual(design, biome, 6, false).style();
                assertNotEquals(Blocks.CUT_SANDSTONE, style.deck());
                assertNotEquals(Blocks.CUT_RED_SANDSTONE, style.deck());
            }
        }
    }

    @Test void classicRoadSurfaceMixAcrossNegativeCoordinates() {
        var world = new World();
        Map<Block, Integer> counts = new HashMap<>();
        for (int column = -50; column < 50; column++) {
            var node = new RoadNode(column, 64, -3, NodeKind.SURFACE);
            var state = RoadStyle.paving(world.level, node.pos(), RoadPlacementSnapshot.empty(), new RoadStyle.Grade(null, false, false), false);
            counts.merge(state.getBlock(), 1, Integer::sum);
        }
        assertEquals(Map.of(Blocks.DIRT_PATH, 70, Blocks.COARSE_DIRT, 20, Blocks.COBBLESTONE, 10), counts);
    }

    @Test void regionalPalettesAndSeededSections() {
        var fallback = RoadPalette.OAK_BRIDGE;
        assertEquals(Blocks.CUT_SANDSTONE, RoadPalette.regionalStyle("desert", fallback).deck());
        assertEquals(Blocks.TERRACOTTA, RoadPalette.regionalStyle("badlands", fallback).support());
        assertEquals(Blocks.MANGROVE_LOG, RoadPalette.regionalStyle("swamp", fallback).support());
        assertEquals(Blocks.BAMBOO_PLANKS, RoadPalette.regionalStyle("jungle", fallback).deck());
        assertEquals(Blocks.DEEPSLATE_BRICKS, RoadPalette.regionalStyle("dark_forest", fallback).edgeDeck());
        assertEquals(Blocks.ANDESITE, RoadPalette.regionalStyle("meadow", fallback).support());
        var design = BridgeDesignCatalog.all().getFirst();
        var deep = BridgeSection.at(12, 80, 0, 30, false, design);
        assertTrue(deep.ribDepth() > BridgeSection.at(12, 80, 0, 2, false, design).ribDepth());
        assertEquals(deep, BridgeSection.at(12, 80, 0, 30, false, design));
        assertTrue(java.util.stream.IntStream.range(0, 80).anyMatch(index ->
                BridgeSection.at(12, 80, index, 30, false, design).pier()
                        != BridgeSection.at(24, 80, index, 30, false, design).pier()));
    }

    private static void assertBridgeRail(BlockState state) {
        assertTrue(
                state.is(BlockTags.FENCES)
                        || state.getBlock() instanceof FenceBlock
                        || state.getBlock() instanceof WallBlock,
                "expected a bridge rail, got " + state
        );
    }
}
