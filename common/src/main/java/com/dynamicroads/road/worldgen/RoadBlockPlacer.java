package com.dynamicroads.road.worldgen;

import com.dynamicroads.road.RoadConfig;
import com.dynamicroads.road.graph.NodeKind;
import com.dynamicroads.road.graph.RoadDirection;
import com.dynamicroads.road.graph.RoadNode;
import com.dynamicroads.road.graph.RoadPlacementSnapshot;
import com.dynamicroads.road.town.ProtectedBox;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.DyeColor;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.entity.SignTextSlot;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluids;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Idempotent biome palette and bridge placement shared by the worldgen feature and the chunk-load
 * fallback.
 *
 * <p>Every write is confined to the target chunk so worldgen never reaches into a neighbour that
 * the {@code WorldGenRegion} has not opened, refused inside a protected town box, and limited to
 * natural terrain so roads never demolish player builds, block entities or unbreakable blocks.
 */
public final class RoadBlockPlacer {
    enum WaterRule {
        OCEAN_STOP,
        LAKE_STOP,
        RIVER_FORD,
        RIVER_BRIDGE
    }

    private record TerrainPlacement(RoadNode node, boolean ford, int sourceGroundY, int remnantTop) {
        TerrainPlacement(RoadNode node, boolean ford, int sourceGroundY) {
            this(node, ford, sourceGroundY, sourceGroundY);
        }
    }

    private record PlacementResult(int placed, BlockPos deckPos, boolean bridge) {
        static PlacementResult none() {
            return new PlacementResult(0, null, false);
        }
    }

    record PathDirection(int dx, int dz) {
        PathDirection perpendicular() {
            return new PathDirection(-this.dz, this.dx);
        }
    }

    private record BridgeSpan(int length, int fromStart, int fromEnd, long anchorKey) {
        boolean endpoint() {
            return this.fromStart <= 1 || this.fromEnd <= 1;
        }
    }

    private record BridgeRunEnd(int distance, RoadNode node) {
    }

    private static final TagKey<Block> LOGS =
            TagKey.create(Registries.BLOCK, Identifier.withDefaultNamespace("logs"));
    private static final TagKey<Block> LEAVES =
            TagKey.create(Registries.BLOCK, Identifier.withDefaultNamespace("leaves"));
    private static final int ROAD_FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_SUPPRESS_DROPS | Block.UPDATE_KNOWN_SHAPE;
    private static final int MIN_POST_DISTANCE = 10;

    /**
     * Natural surface blocks that may be resurfaced. Mirrors the vanilla {@code dirt}, {@code sand},
     * {@code base_stone_overworld}, {@code terracotta} and {@code snow} tags. The explicit set keeps
     * the check working before datapack tags are bound (unit tests, early worldgen).
     */
    private static final Set<Block> NATURAL_GROUND = Set.of(
            Blocks.DIRT,
            Blocks.GRASS_BLOCK,
            Blocks.COARSE_DIRT,
            Blocks.ROOTED_DIRT,
            Blocks.PODZOL,
            Blocks.MYCELIUM,
            Blocks.MUD,
            Blocks.MUDDY_MANGROVE_ROOTS,
            Blocks.MOSS_BLOCK,
            Blocks.GRAVEL,
            Blocks.CLAY,
            Blocks.SAND,
            Blocks.RED_SAND,
            Blocks.SOUL_SAND,
            Blocks.SOUL_SOIL,
            Blocks.SNOW,
            Blocks.SNOW_BLOCK,
            Blocks.STONE,
            Blocks.ANDESITE,
            Blocks.DIORITE,
            Blocks.GRANITE,
            Blocks.DEEPSLATE,
            Blocks.TUFF,
            Blocks.CALCITE,
            Blocks.DRIPSTONE_BLOCK,
            Blocks.TERRACOTTA,
            Blocks.SANDSTONE,
            Blocks.RED_SANDSTONE,
            Blocks.SMOOTH_SANDSTONE
    );

    private RoadBlockPlacer() {
    }

    /**
     * Block bounds of a single chunk. Placement is clipped to these coordinates; width expansion,
     * bridge rails and supports routinely want to step over the chunk edge.
     */
    record ChunkBounds(int minX, int maxX, int minZ, int maxZ) {
        static ChunkBounds of(long chunkKey) {
            ChunkPos chunk = ChunkPos.unpack(chunkKey);
            return new ChunkBounds(
                    chunk.getMinBlockX(),
                    chunk.getMaxBlockX(),
                    chunk.getMinBlockZ(),
                    chunk.getMaxBlockZ()
            );
        }

        boolean contains(int x, int z) {
            return x >= this.minX && x <= this.maxX && z >= this.minZ && z <= this.maxZ;
        }
    }

    public static int placeChunk(
            LevelAccessor level,
            long chunkKey,
            RoadPlacementSnapshot snapshot
    ) {
        return placeChunkInternal(level, chunkKey, snapshot, List.of(), false);
    }

    public static int placeChunk(
            LevelAccessor level,
            long chunkKey,
            RoadPlacementSnapshot snapshot,
            List<ProtectedBox> additionalProtection
    ) {
        return placeChunkInternal(level, chunkKey, snapshot, additionalProtection, false);
    }

    public static int placeChunkTerrainAware(
            LevelAccessor level,
            long chunkKey,
            RoadPlacementSnapshot snapshot
    ) {
        return placeChunkInternal(level, chunkKey, snapshot, List.of(), true);
    }

    public static int placeChunkTerrainAware(
            LevelAccessor level,
            long chunkKey,
            RoadPlacementSnapshot snapshot,
            List<ProtectedBox> additionalProtection
    ) {
        return placeChunkInternal(level, chunkKey, snapshot, additionalProtection, true);
    }

    private record Lane(RoadNode center, RoadNode column, int distanceSquared, boolean verge, boolean landing,
                        PathDirection direction) {
    }

    private record Bank(int deckY, int distance) {
        static Bank nearest(Bank first, Bank second) {
            if (first.distance != second.distance) return first.distance < second.distance ? first : second;
            return first.deckY >= second.deckY ? first : second;
        }
    }

    private static void reserveDeck(RoadNode node, RoadPlacementSnapshot.BridgeRun run, Set<Long> occupied,
                                    Map<Long, Bank> banks) {
        occupied.add(node.blockKey());
        if (run == null || run.axis() == null) return;
        var side = run.axis().perpendicular();
        int minimum = minimumLateralOffset(run.width());
        int maximum = maximumLateralOffset(run.width());
        for (int offset = minimum; offset <= maximum; offset++) {
            int deckX = node.x() + side.dx() * offset;
            int deckZ = node.z() + side.dz() * offset;
            occupied.add(RoadNode.blockKey(deckX, deckZ));
            if (run.fromStart() != 0 && run.fromEnd() != 0) continue;
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    int distance = Math.max(Math.abs(dx), Math.abs(dz));
                    banks.merge(RoadNode.blockKey(deckX + dx, deckZ + dz), new Bank(node.y(), distance), Bank::nearest);
                }
            }
        }
        if (run.lateralStep() != 0) {
            int outer = run.lateralStep() > 0 ? minimum - 1 : maximum + 1;
            int inner = run.lateralStep() > 0 ? maximum : minimum;
            occupied.add(RoadNode.blockKey(node.x() + side.dx() * outer, node.z() + side.dz() * outer));
            occupied.add(RoadNode.blockKey(node.x() + side.dx() * inner - run.axis().dx(),
                    node.z() + side.dz() * inner - run.axis().dz()));
        }
    }

    private static Map<Long, Lane> roadbed(List<RoadNode> nodes, RoadPlacementSnapshot snapshot,
                                          int width, Set<Long> occupied, boolean adaptToTerrain) {
        Map<Long, Lane> lanes = new LinkedHashMap<>();
        Map<Long, Bank> banks = new LinkedHashMap<>();
        int minimum = minimumLateralOffset(width);
        int maximum = maximumLateralOffset(width);
        int bias = minimum + maximum;
        for (RoadNode node : nodes) {
            if (node.isBridge()) {
                reserveDeck(node, snapshot.bridgeRunAt(node.x(), node.z()), occupied, banks);
                continue;
            }
            PathDirection direction = pathDirection(snapshot, node);
            for (int dx = minimum; dx <= maximum; dx++) {
                for (int dz = minimum; dz <= maximum; dz++) {
                    if (direction == null && (dx != 0 || dz != 0)) continue;
                    int scaledX = 2 * dx - bias;
                    int scaledZ = 2 * dz - bias;
                    int radiusSquared = scaledX * scaledX + scaledZ * scaledZ;
                    if (radiusSquared > width * width) continue;
                    long key = RoadNode.blockKey(node.x() + dx, node.z() + dz);
                    int distance = dx * dx + dz * dz;
                    Lane prior = lanes.get(key);
                    if (prior != null && (prior.distanceSquared() < distance || prior.distanceSquared() == distance
                            && prior.center().blockKey() <= node.blockKey())) continue;
                    RoadNode column = distance == 0 ? node : offset(node, dx, dz);
                    lanes.put(key, new Lane(node, column, distance, radiusSquared > (width - 2) * (width - 2), false, direction));
                }
            }
        }
        lanes.keySet().removeAll(occupied);
        banks.forEach((key, bank) -> lanes.computeIfPresent(key, (ignored, lane) -> {
            RoadNode column = lane.column();
            int reference = bank.deckY() + (adaptToTerrain ? 1 : 0);
            int grade = Math.max(0, bank.distance() - 1);
            int height = Math.clamp(column.y(), reference - grade, reference + grade);
            return new Lane(lane.center(), new RoadNode(column.x(), height, column.z(), NodeKind.SURFACE),
                    lane.distanceSquared(), lane.verge(), bank.distance() == 1, lane.direction());
        }));
        occupied.addAll(lanes.keySet());
        return lanes;
    }

    private static int placeChunkInternal(
            LevelAccessor level,
            long chunkKey,
            RoadPlacementSnapshot snapshot,
            List<ProtectedBox> additionalProtection,
            boolean adaptToTerrain
    ) {
        ChunkBounds bounds = ChunkBounds.of(chunkKey);
        int placed = 0;
        List<RoadNode> nodes = snapshot.placementNodes(chunkKey);
        if (nodes.isEmpty()) return 0;
        Map<Long, BridgeDesignCatalog.Design> designs = new LinkedHashMap<>();
        if (nodes.getFirst().isBridge() && nodes.stream().allMatch(RoadNode::isBridge)) {
            for (RoadNode node : nodes) {
                placed += placeBridgeRow(level, snapshot, bounds, node, additionalProtection, adaptToTerrain, designs);
            }
            return placed;
        }
        int width = RoadConfig.get().roadWidth;
        Set<Long> occupied = new HashSet<>();
        Map<Long, Lane> lanes = roadbed(nodes, snapshot, width, occupied, adaptToTerrain);
        if (adaptToTerrain) {
            placed += feather(level, snapshot, bounds, additionalProtection, lanes, occupied);
        }
        List<RoadNode> roadside = new ArrayList<>();
        for (Lane lane : lanes.values()) {
            if (!bounds.contains(lane.column().x(), lane.column().z())) continue;
            PlacementResult result = placeAt(level, snapshot, bounds, lane.column(),
                    additionalProtection, adaptToTerrain, lane.verge(), null, grade(lane, lanes));
            placed += result.placed();
            if (lane.distanceSquared() != 0 || result.deckPos() == null) continue;
            RoadNode node = lane.center();
            if (result.bridge()) {
                PathDirection direction = lane.direction();
                decorateBridge(level, snapshot, bounds, additionalProtection, node, result.deckPos(),
                        direction, width, bridgeSpan(snapshot, node, direction), null);
            } else {
                roadside.add(node);
            }
        }
        for (RoadNode node : nodes) {
            if (!node.isBridge()) {
                if (!bounds.contains(node.x(), node.z())) roadside.add(node);
                continue;
            }
            placed += placeBridgeRow(
                    level, snapshot, bounds, node, additionalProtection, adaptToTerrain, designs
            );
        }
        for (RoadNode node : roadside) {
            Lane lane = lanes.get(node.blockKey());
            PathDirection direction = lane == null ? pathDirection(snapshot, node) : lane.direction();
            if (direction != null) decorateRoadside(level, snapshot, bounds, additionalProtection,
                    node, direction, width, occupied);
        }
        return placed;
    }

    private static int placeBridgeRow(
            LevelAccessor level,
            RoadPlacementSnapshot snapshot,
            ChunkBounds bounds,
            RoadNode node,
            List<ProtectedBox> additionalProtection,
            boolean adaptToTerrain,
            Map<Long, BridgeDesignCatalog.Design> designs
    ) {
        var run = snapshot.bridgeRunAt(node.x(), node.z());
        int width = run == null ? 5 : run.width();
        PathDirection direction = run != null && run.axis() != null
                ? new PathDirection(run.axis().dx(), run.axis().dz()) : pathDirection(snapshot, node);
        if (run != null && run.axis() != null) {
            int margin = run.lateralStep() == 0 ? 0 : 1;
            if (direction.dx() != 0 ? node.x() < bounds.minX() - margin || node.x() > bounds.maxX() + margin
                    : node.z() < bounds.minZ() - margin || node.z() > bounds.maxZ() + margin) return 0;
        }
        BridgeSpan span = run == null ? bridgeSpan(snapshot, node, direction)
                : new BridgeSpan(run.length(), run.fromStart(), run.fromEnd(), run.anchorKey());
        BridgeDesignCatalog.Design bridgeDesign = run == null ? null : designs.get(run.anchorKey());
        if (bridgeDesign == null) {
            var base = BridgeDesignCatalog.select(span.anchorKey(), run == null ? span.length() : run.designLength());
            bridgeDesign = run == null ? BridgeDesignCatalog.contextual(base, node.biome(), node.clearance(), false)
                    : BridgeDesignCatalog.contextual(base, run.biome(), run.depth(), run.civic());
            if (run != null) designs.put(run.anchorKey(), bridgeDesign);
        }
        PlacementResult center = placeAt(
                level,
                snapshot,
                bounds,
                node,
                additionalProtection,
                adaptToTerrain,
                false,
                bridgeDesign, null
        );
        int placed = center.placed();
        if (width > 1 && direction != null) {
            PathDirection lateral = direction.perpendicular();
            int minimum = minimumLateralOffset(width);
            int maximum = maximumLateralOffset(width);
            if (run != null && run.lateralStep() != 0) {
                int shift = Integer.signum(run.lateralStep());
                int outer = shift > 0 ? minimum - 1 : maximum + 1;
                int inner = shift > 0 ? maximum : minimum;
                RoadNode first = offset(node, lateral.dx() * outer, lateral.dz() * outer);
                RoadNode second = offset(node, lateral.dx() * inner - direction.dx(),
                        lateral.dz() * inner - direction.dz());
                for (RoadNode corner : List.of(first, second)) {
                    PlacementResult result = placeAt(level, snapshot, bounds, corner,
                            additionalProtection, adaptToTerrain, true, bridgeDesign, null);
                    if (!result.bridge()) continue;
                    placed += result.placed();
                    addBridgeStructure(level, snapshot, bounds, additionalProtection,
                            corner.pos().below(), bridgeDesign.style().beam());
                    if (!run.openSide(corner == first ? outer : inner)) {
                        addBridgeRail(level, snapshot, bounds, additionalProtection,
                                corner.pos().above(), bridgeDesign.style());
                    }
                }
            }
            for (int lateralOffset = minimum; lateralOffset <= maximum; lateralOffset++) {
                if (lateralOffset == 0) {
                    continue;
                }
                RoadNode lane = offset(
                        node,
                        lateral.dx() * lateralOffset,
                        lateral.dz() * lateralOffset
                );
                placed += placeAt(
                        level,
                        snapshot,
                        bounds,
                        lane,
                        additionalProtection,
                        adaptToTerrain,
                        lateralOffset == minimum || lateralOffset == maximum,
                        bridgeDesign, null
                ).placed();
            }
        }
        boolean outside = !bounds.contains(node.x(), node.z());
        if (center.bridge() || outside) {
            decorateBridge(
                    level,
                    snapshot,
                    bounds,
                    additionalProtection,
                    node,
                    outside ? node.pos() : center.deckPos(),
                    direction,
                    width,
                    span,
                    bridgeDesign
            );
        }
        return placed;
    }

    private static RoadStyle.Grade grade(Lane lane, Map<Long, Lane> lanes) {
        if (lane.landing()) return new RoadStyle.Grade(null, false, true);
        RoadNode column = lane.column();
        Direction uphill = null;
        int lower = 0;
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            Lane adjacent = lanes.get(RoadNode.blockKey(column.x() + direction.getStepX(), column.z() + direction.getStepZ()));
            if (adjacent == null || adjacent.column().y() != column.y() - 1) continue;
            lower++;
            uphill = direction.getOpposite();
        }
        return new RoadStyle.Grade(lower == 1 ? uphill : null, lower > 1, false);
    }

    private static PlacementResult placeAt(
            LevelAccessor level,
            RoadPlacementSnapshot snapshot,
            ChunkBounds bounds,
            RoadNode node,
            List<ProtectedBox> additionalProtection,
            boolean adaptToTerrain,
            boolean edgeLane,
            BridgeDesignCatalog.Design bridgeDesign,
            RoadStyle.Grade grade
    ) {
        if (!bounds.contains(node.x(), node.z())) return PlacementResult.none();
        TerrainPlacement placement = adaptToTerrain && !node.isBridge()
                ? terrainPlacement(level, node)
                : new TerrainPlacement(node, false, node.y());
        if (adaptToTerrain && grade != null && grade.landing()) {
            int ground = placement == null ? node.y() - 1 : placement.sourceGroundY();
            int top = placement == null ? level.getHeight(Heightmap.Types.WORLD_SURFACE, node.x(), node.z()) - 1
                    : placement.remnantTop();
            placement = new TerrainPlacement(groundNode(node, node.y() - 1), false, ground, top);
        }
        if (placement == null) {
            return PlacementResult.none();
        }
        RoadNode placedNode = placement.node();
        BlockPos pos = placedNode.pos();
        if (!isWritable(bounds, snapshot, additionalProtection, pos)) {
            return PlacementResult.none();
        }
        if (adaptToTerrain && !node.isBridge() && placement.remnantTop() > pos.getY()) {
            clearElevatedRoadRemnants(
                    level,
                    snapshot,
                    bounds,
                    additionalProtection,
                    pos, placement.remnantTop()
            );
        }
        BlockState current = level.getBlockState(pos);
        RoadVegetation.clear(level, snapshot, bounds, additionalProtection, pos, current);

        if (placement.ford()) {
            if (current.getFluidState().getType() == Fluids.WATER || canReshape(current)) {
                write(level, snapshot, bounds, additionalProtection, pos,
                        Blocks.GRAVEL.defaultBlockState());
            }
            clearAbove(level, snapshot, bounds, additionalProtection, pos, 2);
            return new PlacementResult(1, pos, false);
        }

        if (placedNode.isBridge()) {
            RoadPalette.BridgeStyle style = bridgeDesign == null
                    ? RoadPalette.bridgeStyle(level, pos)
                    : bridgeDesign.style();
            BlockState deck = (edgeLane ? style.edgeDeck() : style.deck()).defaultBlockState();
            if (!RoadPalette.isBridgeDeck(current)
                    && (!canReshape(current)
                    || !write(level, snapshot, bounds, additionalProtection, pos,
                    deck))) {
                // Do not demolish an existing build just to raise a bridge deck.
                return PlacementResult.none();
            }
            clearAbove(level, snapshot, bounds, additionalProtection, pos, 3);
            return new PlacementResult(1, pos, true);
        }

        boolean surfaced = false;
        if (!RoadPalette.isExistingStreet(current)) {
            if (!canReshape(current) || !write(level, snapshot, bounds, additionalProtection, pos,
                    RoadStyle.paving(level, pos, snapshot, grade, edgeLane))) {
                return PlacementResult.none();
            }
            surfaced = true;
        }
        if (surfaced) {
            addFoundation(level, snapshot, bounds, additionalProtection, pos);
        }
        int cut = adaptToTerrain ? placement.sourceGroundY() - pos.getY() : 0;
        clearAbove(level, snapshot, bounds, additionalProtection, pos, Math.clamp(cut + 1, 3, 12));
        return new PlacementResult(1, pos, false);
    }

    private static TerrainPlacement terrainPlacement(LevelAccessor level, RoadNode node) {
        int surface = level.getHeight(Heightmap.Types.WORLD_SURFACE, node.x(), node.z());
        if (surface <= level.getMinY() || surface >= level.getMaxY()) {
            return new TerrainPlacement(node, false, node.y(), surface - 1);
        }
        int remnantTop = Integer.MIN_VALUE;
        int minimumY = Math.max(level.getMinY() + 1, surface - 96);
        for (int y = surface - 1; y >= minimumY; y--) {
            BlockPos cursor = new BlockPos(node.x(), y, node.z());
            BlockState state = level.getBlockState(cursor);
            if (state.getFluidState().getType() == Fluids.WATER) {
                return waterPlacement(level, node, surface, y);
            }
            if (!state.getFluidState().isEmpty()) {
                return new TerrainPlacement(node, false, node.y(), surface - 1);
            }
            if (isFrozenSurface(state)) {
                // Snow layers and ice are weather on top of the terrain, not road foundations.
                // Continue downward so the road is cut into the ground below them.
                continue;
            }
            if (RoadPalette.isRoadRemnant(state)) {
                remnantTop = Math.max(remnantTop, y);
                BlockState below = level.getBlockState(cursor.below());
                if (isNaturalGround(below)) {
                    return new TerrainPlacement(
                            groundNode(node, gradedGroundY(node, y)),
                            false,
                            y, remnantTop
                    );
                }
                continue;
            }
            if (isNaturalGround(state)) {
                // WORLD_SURFACE includes canopies. Continue through leaves and trunks so the
                // road is cut into the actual ground instead of being placed on top of a tree.
                return new TerrainPlacement(
                        groundNode(node, gradedGroundY(node, y)),
                        false,
                        y, Math.max(y, remnantTop)
                );
            }
            if (state.isAir()
                    || state.is(BlockTags.FLOWERS)
                    || state.is(LOGS)
                    || state.is(LEAVES)
                    || isFoliage(state.getBlock())
                    || isTrunk(state.getBlock())) {
                continue;
            }
            // Unknown solid terrain is not safe to excavate blindly. Keep it as a protected
            // vertical position; placement will refuse to overwrite it if it is artificial.
            return new TerrainPlacement(
                    groundNode(node, gradedGroundY(node, y)),
                    false,
                    y, Math.max(y, remnantTop)
            );
        }
        return new TerrainPlacement(
                new RoadNode(node.x(), Math.max(level.getMinY() + 1, surface - 1), node.z(),
                        NodeKind.SURFACE),
                false,
                surface - 1
        );
    }

    private static TerrainPlacement waterPlacement(
            LevelAccessor level,
            RoadNode node,
            int surface,
            int waterTop
    ) {
        var biome = level.getBiome(new BlockPos(node.x(), surface, node.z()));
        int floor = level.getHeight(Heightmap.Types.OCEAN_FLOOR, node.x(), node.z());
        WaterRule rule = waterRule(
                biome.is(BiomeTags.IS_OCEAN),
                biome.is(BiomeTags.IS_RIVER),
                surface - floor,
                RoadConfig.get().smallRiverMaximumDepth
        );
        if (rule == WaterRule.OCEAN_STOP || rule == WaterRule.LAKE_STOP) {
            if (canBridgeOcean(node, surface - floor)) {
                return new TerrainPlacement(
                        new RoadNode(
                                node.x(),
                                Math.max(node.y(), waterTop + 2),
                                node.z(),
                                NodeKind.BRIDGE
                        ),
                        false,
                        waterTop, surface - 1
                );
            }
            // Only a planned bridge node is allowed to cross standing water. If no bridge was
            // planned, stop rather than emitting an incomplete land stub.
            return null;
        }
        boolean ford = rule == WaterRule.RIVER_FORD;
        return new TerrainPlacement(
                new RoadNode(
                        node.x(),
                        ford ? waterTop : Math.max(node.y(), waterTop + 2),
                        node.z(),
                        ford ? NodeKind.SURFACE : NodeKind.BRIDGE
                ),
                ford,
                waterTop, surface - 1
        );
    }

    private static RoadNode groundNode(RoadNode node, int groundY) {
        return node.isBridge()
                ? node
                : new RoadNode(node.x(), groundY, node.z(), NodeKind.SURFACE);
    }

    /**
     * Preserves a smoothed macro grade over shallow divots. The sampled surface is one block
     * above the physical road target, so {@code node.y() - 1} is compared with the actual ground.
     * Large discrepancies fall back to the current chunk to avoid trusting stale saved geometry.
     */
    private static int gradedGroundY(RoadNode node, int actualGroundY) {
        if (node.kind() != NodeKind.SURFACE) {
            return actualGroundY;
        }
        int plannedGroundY = node.y() - 1;
        int difference = plannedGroundY - actualGroundY;
        return Math.abs(difference) <= 8 ? plannedGroundY : actualGroundY;
    }

    static boolean canBridgeOcean(RoadNode node, int depth) {
        return node.isBridge() && depth <= RoadConfig.get().bridgeMaximumDepth;
    }

    static WaterRule waterRule(boolean ocean, boolean river, int depth, int smallRiverMaximumDepth) {
        if (ocean) {
            return WaterRule.OCEAN_STOP;
        }
        if (!river) {
            return WaterRule.LAKE_STOP;
        }
        return depth <= smallRiverMaximumDepth
                ? WaterRule.RIVER_FORD
                : WaterRule.RIVER_BRIDGE;
    }

    private static PathDirection pathDirection(RoadPlacementSnapshot snapshot, RoadNode node) {
        RoadDirection exact = snapshot.directionAt(node.x(), node.z());
        if (exact != null) {
            return new PathDirection(exact.dx(), exact.dz());
        }
        int[][] directions = {
                {1, 0}, {0, 1}, {1, 1}, {1, -1},
                {-1, 0}, {0, -1}, {-1, -1}, {-1, 1}
        };
        for (int distance = 1; distance <= 2; distance++) {
            int sumX = 0;
            int sumZ = 0;
            int count = 0;
            int firstX = 0;
            int firstZ = 0;
            for (int[] direction : directions) {
                if (snapshot.nodeAt(
                        node.x() + direction[0] * distance,
                        node.z() + direction[1] * distance
                ) != null) {
                    if (count == 0) {
                        firstX = direction[0];
                        firstZ = direction[1];
                    }
                    sumX += direction[0];
                    sumZ += direction[1];
                    count++;
                }
            }
            if (count > 0) {
                return dominantDirection(
                        sumX == 0 && sumZ == 0 ? firstX : sumX,
                        sumX == 0 && sumZ == 0 ? firstZ : sumZ
                );
            }
        }
        return null;
    }

    static PathDirection dominantDirection(int dx, int dz) {
        int absoluteX = Math.abs(dx);
        int absoluteZ = Math.abs(dz);
        int signX = Integer.signum(dx);
        int signZ = Integer.signum(dz);
        if (absoluteX > absoluteZ * 2) {
            return new PathDirection(signX, 0);
        }
        if (absoluteZ > absoluteX * 2) {
            return new PathDirection(0, signZ);
        }
        return new PathDirection(signX, signZ);
    }

    private static BridgeSpan bridgeSpan(
            RoadPlacementSnapshot snapshot,
            RoadNode node,
            PathDirection direction
    ) {
        RoadPlacementSnapshot.BridgeRun indexed = snapshot.bridgeRunAt(node.x(), node.z());
        if (indexed != null) {
            return new BridgeSpan(
                    indexed.length(),
                    indexed.fromStart(),
                    indexed.fromEnd(),
                    indexed.anchorKey()
            );
        }
        if (direction == null) {
            return new BridgeSpan(1, 0, 0, node.blockKey());
        }
        BridgeRunEnd backward = walkBridge(snapshot, node, direction, -1);
        BridgeRunEnd forward = walkBridge(snapshot, node, direction, 1);
        return new BridgeSpan(
                backward.distance() + forward.distance() + 1,
                backward.distance(),
                forward.distance(),
                backward.node().blockKey()
        );
    }

    /**
     * Follows the actual block-connected bridge chain. Looking only at a quantized tangent misses
     * 2:1 and other shallow bridge axes, where the next block alternates between an axial and a
     * diagonal neighbour.
     */
    private static BridgeRunEnd walkBridge(
            RoadPlacementSnapshot snapshot,
            RoadNode node,
            PathDirection direction,
            int sign
    ) {
        RoadNode current = node;
        RoadNode previous = null;
        int walked = 0;
        for (int searched = 1; searched <= 256; searched++) {
            RoadNode best = null;
            int bestProgress = 0;
            int bestStep = 0;
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) {
                        continue;
                    }
                    RoadNode candidate = snapshot.nodeAt(current.x() + dx, current.z() + dz);
                    if (candidate == null
                            || !candidate.isBridge()
                            || previous != null && candidate.blockKey() == previous.blockKey()) {
                        continue;
                    }
                    int progress = (dx * direction.dx() + dz * direction.dz()) * sign;
                    if (progress <= 0 || progress < bestProgress) {
                        continue;
                    }
                    int step = Math.max(Math.abs(dx), Math.abs(dz));
                    if (progress > bestProgress || step > bestStep) {
                        best = candidate;
                        bestProgress = progress;
                        bestStep = step;
                    }
                }
            }
            if (best == null) {
                break;
            }
            previous = current;
            current = best;
            walked++;
        }
        return new BridgeRunEnd(walked, current);
    }

    static int minimumLateralOffset(int width) {
        return -((width - 1) / 2);
    }

    static int maximumLateralOffset(int width) {
        return width / 2;
    }

    private static void decorateBridge(
            LevelAccessor level,
            RoadPlacementSnapshot snapshot,
            ChunkBounds bounds,
            List<ProtectedBox> additionalProtection,
            RoadNode node,
            BlockPos deckPos,
            PathDirection direction,
            int width,
            BridgeSpan span,
            BridgeDesignCatalog.Design design
    ) {
        RoadPalette.BridgeStyle style = design == null
                ? RoadPalette.bridgeStyle(level, deckPos)
                : design.style();
        int minimum = minimumLateralOffset(width);
        int maximum = maximumLateralOffset(width);
        var run = snapshot.bridgeRunAt(node.x(), node.z());
        BridgeSection section = run == null || design == null ? null : BridgeSection.at(
                run.anchorKey(), run.length(), run.fromStart(), run.depth(), run.civic(), design);
        boolean lanternColumn = section != null ? section.lantern()
                : Math.floorMod(node.blockKey(), Math.max(6, RoadConfig.get().bridgeRailSpacing * 2)) == 0;

        if (direction == null) {
            addBridgeRail(level, snapshot, bounds, additionalProtection, deckPos.north().above(), style);
            addBridgeRail(level, snapshot, bounds, additionalProtection, deckPos.south().above(), style);
            addBridgeRail(level, snapshot, bounds, additionalProtection, deckPos.east().above(), style);
            addBridgeRail(level, snapshot, bounds, additionalProtection, deckPos.west().above(), style);
        } else {
            PathDirection lateral = direction.perpendicular();
            for (int offset : new int[]{minimum, maximum}) {
                if (run != null && run.openSide(offset)) continue;
                BlockPos edge = deckPos.offset(
                        lateral.dx() * offset,
                        0,
                        lateral.dz() * offset
                );
                if (section != null && section.portalHeight() > 0) {
                    addBridgePost(level, snapshot, bounds, additionalProtection, edge.above(), style);
                } else if (lanternColumn && (design == null || design.lanterns())) {
                    addBridgePost(
                            level,
                            snapshot,
                            bounds,
                            additionalProtection,
                            edge.above(),
                            style
                    );
                    addBridgeLantern(
                            level,
                            snapshot,
                            bounds,
                            additionalProtection,
                            edge.above(2),
                            run == null ? Blocks.LANTERN : RoadLighting.select(run.biome(),
                                    RoadStyle.select(run.biome(), null)).light()
                    );
                } else {
                    addBridgeRail(level, snapshot, bounds, additionalProtection, edge.above(), style);
                }
            }
        }

        if (direction == null) {
            addSupport(level, snapshot, bounds, additionalProtection, deckPos, style);
            return;
        }

        PathDirection lateral = direction.perpendicular();
        addBridgeCrossBeam(
                level,
                snapshot,
                bounds,
                additionalProtection,
                deckPos.below(),
                lateral,
                minimum,
                maximum,
                section != null && section.weathered() ? style.pierBase() : style.beam()
        );

        int supportSpacing = design == null ? 10 : design.pierSpacing();
        int supportCoordinate = span.fromStart();
        int distanceToSupport = Math.floorMod(supportCoordinate, supportSpacing);
        distanceToSupport = Math.min(
                distanceToSupport,
                supportSpacing - distanceToSupport
        );
        BridgeDesignCatalog.Form form = design == null
                ? BridgeDesignCatalog.Form.BEAM
                : design.form();
        boolean arched = form.masonry() || form == BridgeDesignCatalog.Form.TRESTLE
                || form == BridgeDesignCatalog.Form.ARCH
                || form == BridgeDesignCatalog.Form.DOUBLE_ARCH
                || form == BridgeDesignCatalog.Form.VIADUCT
                || form == BridgeDesignCatalog.Form.COVERED
                || form == BridgeDesignCatalog.Form.RUINED;
        int maximumDepth = design == null ? 3 : design.archDepth();
        if (section != null && section.portalHeight() > 0) {
            addPortal(level, snapshot, bounds, additionalProtection, deckPos, lateral, minimum, maximum,
                    section.portalHeight(), style);
        }
        if (form.masonry() && section != null && !section.pier() && !span.endpoint()) {
            int depth = section.ribDepth();
            int first = section.openSpandrel() ? depth - 1 : 2;
            for (int offset : new int[]{minimum, maximum}) {
                BlockPos edge = deckPos.offset(lateral.dx() * offset, 0, lateral.dz() * offset);
                if (!bounds.contains(edge.getX(), edge.getZ())) continue;
                for (int layer = first; layer <= depth; layer++) {
                    Block material = layer == depth ? style.brace() : section.weathered() ? style.pierBase() : style.beam();
                    addBridgeStructure(level, snapshot, bounds, additionalProtection, edge.below(layer), material);
                }
            }
        } else if (!form.masonry() && arched && (section != null || maximumDepth > 0 && distanceToSupport <= maximumDepth + 1)) {
            int depth = section == null ? maximumDepth - distanceToSupport : section.ribDepth();
            for (int offset : new int[]{minimum, maximum}) {
                BlockPos edge = deckPos.offset(
                        lateral.dx() * offset,
                        0,
                        lateral.dz() * offset
                );
                addBridgeArchRibs(
                        level,
                        snapshot,
                        bounds,
                        additionalProtection,
                        edge,
                        depth,
                        style
                );
            }
        }

        if (span.endpoint()) {
            addBridgeAbutment(
                    level,
                    snapshot,
                    bounds,
                    additionalProtection,
                    deckPos,
                    lateral,
                    minimum,
                    maximum,
                    style
            );
        }

        boolean supportColumn = span.endpoint() || (section == null ? distanceToSupport == 0 : section.pier());
        if (supportColumn && !span.endpoint()) {
            addBridgeCrossBeam(
                    level,
                    snapshot,
                    bounds,
                    additionalProtection,
                    deckPos.below(2),
                    lateral,
                    minimum,
                    maximum,
                    style.beam()
            );
            if (form.masonry() || form == BridgeDesignCatalog.Form.ARCH
                    || form == BridgeDesignCatalog.Form.DOUBLE_ARCH
                    || form == BridgeDesignCatalog.Form.VIADUCT
                    || form == BridgeDesignCatalog.Form.COVERED) {
                addBridgeCrossBeam(
                        level,
                        snapshot,
                        bounds,
                        additionalProtection,
                        deckPos.below(3),
                        lateral,
                        minimum,
                        maximum,
                        style.beam()
                );
            }
            addSupport(level, snapshot, bounds, additionalProtection, deckPos, style);
            for (int offset : new int[]{minimum, maximum}) {
                BlockPos support = deckPos.offset(
                        lateral.dx() * offset,
                        0,
                        lateral.dz() * offset
                );
                if (isWritable(bounds, snapshot, additionalProtection, support)) {
                    addSupport(
                            level,
                            snapshot,
                            bounds,
                            additionalProtection,
                            support,
                            style
                    );
                }
            }
        }

        if (design != null && design.roof()) {
            addBridgeRoofModules(
                    level,
                    snapshot,
                    bounds,
                    additionalProtection,
                    deckPos,
                    lateral,
                    minimum,
                    maximum,
                    span,
                    design
            );
        }
    }

    private static void addPortal(LevelAccessor level, RoadPlacementSnapshot snapshot, ChunkBounds bounds,
                                  List<ProtectedBox> protection, BlockPos deck, PathDirection lateral,
                                  int minimum, int maximum, int height, RoadPalette.BridgeStyle style) {
        for (int offset = minimum; offset <= maximum; offset++) {
            BlockPos base = deck.offset(lateral.dx() * offset, 0, lateral.dz() * offset);
            if (!bounds.contains(base.getX(), base.getZ())) continue;
            int inset = Math.min(offset - minimum, maximum - offset);
            for (int layer = inset == 0 ? 2 : inset == 1 ? 4 : 5; layer <= height; layer++) {
                if (height > 6 && inset == 1 && layer == 7) continue;
                Block material = layer == height ? style.edgeDeck() : layer == 5 ? style.beam() : style.post();
                addBridgeStructure(level, snapshot, bounds, protection, base.above(layer), material);
            }
        }
    }

    private static void addBridgeAbutment(
            LevelAccessor level,
            RoadPlacementSnapshot snapshot,
            ChunkBounds bounds,
            List<ProtectedBox> additionalProtection,
            BlockPos deckPos,
            PathDirection lateral,
            int minimum,
            int maximum,
            RoadPalette.BridgeStyle style
    ) {
        for (int offset = minimum - 1; offset <= maximum + 1; offset++) {
            BlockPos footing = deckPos.offset(
                    lateral.dx() * offset,
                    -1,
                    lateral.dz() * offset
            );
            addSupport(level, snapshot, bounds, additionalProtection, footing.above(), style);
            addBridgeStructure(
                    level,
                    snapshot,
                    bounds,
                    additionalProtection,
                    footing,
                    style.pierBase()
            );
            addBridgeStructure(
                    level,
                    snapshot,
                    bounds,
                    additionalProtection,
                    footing.below(),
                    style.support()
            );
        }
    }

    /**
     * Covered/gallery bridges repeat a post bay and a roof bay. Short crossings collapse to the
     * two abutment portals because the same module loop naturally emits no intermediate bay.
     */
    private static void addBridgeRoofModules(
            LevelAccessor level,
            RoadPlacementSnapshot snapshot,
            ChunkBounds bounds,
            List<ProtectedBox> additionalProtection,
            BlockPos deckPos,
            PathDirection lateral,
            int minimum,
            int maximum,
            BridgeSpan span,
            BridgeDesignCatalog.Design design
    ) {
        boolean bayBoundary = span.fromStart() == 0
                || span.fromEnd() == 0
                || Math.floorMod(span.fromStart(), design.bayLength()) == 0;
        int leftEave = minimum - 1;
        int rightEave = maximum + 1;
        for (int offset = leftEave; offset <= rightEave; offset++) {
            BlockPos beam = deckPos.offset(
                    lateral.dx() * offset,
                    4,
                    lateral.dz() * offset
            );
            addBridgeStructure(
                    level,
                    snapshot,
                    bounds,
                    additionalProtection,
                    beam,
                    design.style().edgeDeck()
            );
        }
        for (int offset = minimum; offset <= maximum; offset++) {
            BlockPos canopy = deckPos.offset(
                    lateral.dx() * offset,
                    5,
                    lateral.dz() * offset
            );
            addBridgeStructure(
                    level,
                    snapshot,
                    bounds,
                    additionalProtection,
                    canopy,
                    design.style().edgeDeck()
            );
        }
        if (!bayBoundary) {
            return;
        }
        var run = snapshot.bridgeRunAt(deckPos.getX(), deckPos.getZ());
        for (int offset : new int[]{minimum, maximum}) {
            if (run != null && run.openSide(offset)) continue;
            BlockPos edge = deckPos.offset(
                    lateral.dx() * offset,
                    0,
                    lateral.dz() * offset
            );
            for (int height = 2; height <= 3; height++) {
                addBridgeStructure(
                        level,
                        snapshot,
                        bounds,
                        additionalProtection,
                        edge.above(height),
                        design.style().post()
                );
            }
        }
    }

    private static int feather(LevelAccessor level, RoadPlacementSnapshot snapshot, ChunkBounds bounds,
                               List<ProtectedBox> protection, Map<Long, Lane> lanes, Set<Long> occupied) {
        if (lanes.isEmpty()) return 0;
        RoadNode[] nearest = new RoadNode[256];
        int[] distances = new int[256];
        for (long key : occupied) {
            int x = (int) (key >> 32);
            int z = (int) key;
            if (bounds.contains(x, z)) distances[(z & 15) * 16 + (x & 15)] = -1;
        }
        for (Lane lane : lanes.values()) {
            RoadNode column = lane.column();
            if (column.kind() != NodeKind.SURFACE || lane.landing() || lane.direction() == null) continue;
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    int squared = dx * dx + dz * dz;
                    if (squared > 9 || !bounds.contains(column.x() + dx, column.z() + dz)) continue;
                    int slot = ((column.z() + dz) & 15) * 16 + ((column.x() + dx) & 15);
                    if (distances[slot] < 0) continue;
                    if (nearest[slot] == null || squared < distances[slot]
                            || squared == distances[slot] && column.blockKey() < nearest[slot].blockKey()) {
                        nearest[slot] = column;
                        distances[slot] = squared;
                    }
                }
            }
        }
        int placed = 0;
        for (int slot = 0; slot < nearest.length; slot++) {
            RoadNode node = nearest[slot];
            if (node == null) continue;
            int x = bounds.minX() + (slot & 15);
            int z = bounds.minZ() + (slot >> 4);
            int distance = (int) Math.ceil(Math.sqrt(distances[slot]));
            int surfaceY = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
            if (surfaceY <= level.getMinY()) continue;
            int ground = level.getBlockState(new BlockPos(x, surfaceY, z)).is(Blocks.SNOW) ? surfaceY - 1 : surfaceY;
            int delta = ground - (node.y() - 1);
            if (Math.abs(delta) > 8 || ground <= level.getMinY()) continue;
            BlockPos surface = new BlockPos(x, ground, z);
            if (!isNaturalGround(level.getBlockState(surface))) continue;
            int target = node.y() - 1 + Math.clamp(delta, -distance, distance);
            if (target == ground) continue;
            BlockPos top = new BlockPos(x, target, z);
            boolean safe = true;
            for (int height = Math.min(ground, target); height <= Math.max(surfaceY, target); height++) {
                BlockPos cursor = new BlockPos(x, height, z);
                if (!isWritable(bounds, snapshot, protection, cursor)
                        || !canReshape(level.getBlockState(cursor))) {
                    safe = false;
                    break;
                }
            }
            if (!safe) continue;
            BlockState patch = distance > 1 || surfaceY != ground ? level.getBlockState(surface)
                    : RoadPalette.shoulder(level, top, delta > 2);
            for (int height = surfaceY; height > target; height--) {
                write(level, snapshot, bounds, protection, new BlockPos(x, height, z),
                        Blocks.AIR.defaultBlockState());
            }
            for (int height = ground + 1; height < target; height++) {
                write(level, snapshot, bounds, protection, new BlockPos(x, height, z),
                        RoadPalette.shoulder(level, top, true));
            }
            if (write(level, snapshot, bounds, protection, top, patch)) placed++;
        }
        return placed;
    }

    private static RoadNode roadsideVerge(RoadNode node, PathDirection direction, int width, int side) {
        PathDirection lateral = direction.perpendicular();
        int distance = side == 0 ? minimumLateralOffset(width) - 1 : maximumLateralOffset(width) + 1;
        int sign = lateral.dx() < 0 || lateral.dx() == 0 && lateral.dz() < 0 ? -1 : 1;
        return offset(node, lateral.dx() * sign * distance, lateral.dz() * sign * distance);
    }

    private static boolean hasEarlierPost(RoadPlacementSnapshot snapshot, RoadNode node, RoadNode verge, int width) {
        int reach = MIN_POST_DISTANCE + maximumLateralOffset(width);
        for (int chunkX = (verge.x() - reach) >> 4; chunkX <= (verge.x() + reach) >> 4; chunkX++) {
            for (int chunkZ = (verge.z() - reach) >> 4; chunkZ <= (verge.z() + reach) >> 4; chunkZ++) {
                for (RoadNode other : snapshot.nodesForChunk(ChunkPos.pack(chunkX, chunkZ))) {
                    if (other.isBridge() || other.blockKey() >= node.blockKey()
                            || Math.abs(other.x() - verge.x()) > reach || Math.abs(other.z() - verge.z()) > reach
                            || !RoadLighting.onPostGrid(other.x()) && !RoadLighting.onPostGrid(other.z())) continue;
                    PathDirection direction = pathDirection(snapshot, other);
                    if (direction == null) continue;
                    int along = direction.dx() != 0 ? other.x() : other.z();
                    int side = RoadLighting.postSide(along, RoadLighting.spacing(along, other, snapshot));
                    if (side < 0) continue;
                    RoadNode candidate = roadsideVerge(other, direction, width, side);
                    int dx = candidate.x() - verge.x();
                    int dz = candidate.z() - verge.z();
                    if (dx * dx + dz * dz < MIN_POST_DISTANCE * MIN_POST_DISTANCE) return true;
                }
            }
        }
        return false;
    }

    private static void decorateRoadside(
            LevelAccessor level,
            RoadPlacementSnapshot snapshot,
            ChunkBounds bounds,
            List<ProtectedBox> additionalProtection,
            RoadNode node,
            PathDirection direction,
            int width,
            Set<Long> occupied
    ) {
        int along = direction.dx() != 0 ? node.x() : node.z();
        int spacing = RoadLighting.spacing(along, node, snapshot);
        int postSide = RoadLighting.postSide(along, spacing);
        int plantSide = switch (Math.floorMod(along, 11)) {
            case 0 -> 0;
            case 6 -> 1;
            default -> -1;
        };
        if (postSide < 0 && plantSide < 0) return;
        for (int side = 0; side < 2; side++) {
            if (side != postSide && side != plantSide) continue;
            RoadNode verge = roadsideVerge(node, direction, width, side);
            if (!bounds.contains(verge.x(), verge.z()) || occupied.contains(verge.blockKey())) continue;
            if (side == postSide && hasEarlierPost(snapshot, node, verge, width)) continue;
            String biome = RoadStyle.biome(level, verge.pos());
            RoadStyle style = RoadStyle.select(biome, snapshot.nearbyTown(verge.pos()));
            if (side == postSide) {
                var lighting = RoadLighting.select(biome, style);
                Direction inward = verge.z() != node.z()
                        ? (verge.z() < node.z() ? Direction.SOUTH : Direction.NORTH)
                        : (verge.x() < node.x() ? Direction.EAST : Direction.WEST);
                placePost(level, snapshot, bounds, additionalProtection, verge, lighting, inward, spacing);
            } else {
                Block plant = switch (style) {
                    case TAIGA, CABIN -> Blocks.SWEET_BERRY_BUSH;
                    case CHERRY -> Blocks.CHERRY_SAPLING;
                    case COTTAGE, FARM -> Blocks.OXEYE_DAISY;
                    default -> null;
                };
                if (plant == null) continue;
                BlockPos pos = verge.pos();
                if (level.getBlockState(pos).isAir() && level.getBlockState(pos.below()).is(BlockTags.DIRT)) {
                    write(level, snapshot, bounds, additionalProtection, pos, plant.defaultBlockState());
                }
            }
        }
    }

    private static void placePost(LevelAccessor level, RoadPlacementSnapshot snapshot, ChunkBounds bounds,
                                  List<ProtectedBox> additionalProtection, RoadNode verge, RoadLighting lighting,
                                  Direction inward, int spacing) {
        TerrainPlacement terrain = terrainPlacement(level, verge);
        if (terrain == null || terrain.ford()) {
            return;
        }
        BlockPos ground = new BlockPos(verge.x(), terrain.sourceGroundY(), verge.z());
        BlockState groundState = level.getBlockState(ground);
        if (!isNaturalGround(groundState)) {
            return;
        }
        var design = lighting.design(ground, spacing);
        var parts = lighting.build(design, ground, inward);
        if (!postFits(level, snapshot, bounds, additionalProtection, parts)) {
            parts = null;
            for (Direction facing : new Direction[]{inward, inward.getClockWise(), inward.getCounterClockWise(), inward.getOpposite()}) {
                if (design == RoadLighting.Design.HOOK && facing == inward) continue;
                var hook = lighting.build(RoadLighting.Design.HOOK, ground, facing);
                if (postFits(level, snapshot, bounds, additionalProtection, hook)) {
                    parts = hook;
                    break;
                }
            }
            if (parts == null) return;
        }
        for (var part : parts.entrySet()) {
            BlockPos pos = part.getKey();
            if (!write(level, snapshot, bounds, additionalProtection, pos, part.getValue())) return;
            if (part.getValue().is(Blocks.SPRUCE_WALL_SIGN) && level.getBlockEntity(pos) instanceof SignBlockEntity sign) {
                boolean left = pos.getY() == ground.getY() + 6;
                List<Component> lines = List.of(Component.empty(), Component.literal(left ? "<-- Hwy #1" : "Hwy #2 -->"),
                        Component.empty(), Component.empty());
                SignText text = new SignText(lines, lines, DyeColor.YELLOW, true);
                if (sign.hasLevel() && level == sign.getLevel()) {
                    sign.setText(text, SignTextSlot.FRONT);
                } else {
                    sign.applyComponents(DataComponentMap.EMPTY, DataComponentPatch.builder()
                            .set(DataComponents.SIGN_TEXT_FRONT, text).build());
                }
            }
        }
    }

    private static boolean postFits(LevelAccessor level, RoadPlacementSnapshot snapshot, ChunkBounds bounds,
                                    List<ProtectedBox> protection, Map<BlockPos, BlockState> parts) {
        var border = level.getWorldBorder();
        for (BlockPos pos : parts.keySet()) {
            if (pos.getY() > level.getMaxY() || !isWritable(bounds, snapshot, protection, pos)
                    || border != null && !border.isWithinBounds(pos)) return false;
            BlockState state = level.getBlockState(pos);
            if (state.hasBlockEntity() || !state.getFluidState().isEmpty()
                    || !state.isAir() && !state.canBeReplaced()) return false;
        }
        return true;
    }

    /**
     * Chunk clipping plus town-box protection. A position inside any protected box is never
     * written, whether that would be a road surface, a rail, a support or an air clear.
     */
    static boolean isWritable(ChunkBounds bounds, RoadPlacementSnapshot snapshot, BlockPos pos) {
        return isWritable(bounds, snapshot, List.of(), pos);
    }

    static boolean isWritable(
            ChunkBounds bounds,
            RoadPlacementSnapshot snapshot,
            List<ProtectedBox> additionalProtection,
            BlockPos pos
    ) {
        return bounds.contains(pos.getX(), pos.getZ())
                && !snapshot.isProtected(pos.getX(), pos.getY(), pos.getZ())
                && !ProtectedBox.blocked(additionalProtection, pos.getX(), pos.getY(), pos.getZ(), 0);
    }

    /**
     * True when a block can be replaced without destroying anything the player or a structure
     * cares about: air, replaceable plant/fluid layers, foliage, and natural ground.
     */
    static boolean canReshape(BlockState state) {
        if (state.isAir()) {
            return true;
        }
        if (state.hasBlockEntity()) {
            return false;
        }
        if (isUnbreakable(state)) {
            return false;
        }
        if (state.canBeReplaced()) {
            return true;
        }
        if (state.is(LOGS) || state.is(LEAVES) || state.is(BlockTags.FLOWERS)
                || isFoliage(state.getBlock()) || isTrunk(state.getBlock())) {
            return true;
        }
        return isNaturalGround(state)
                || state.is(BlockTags.DIRT)
                || state.is(BlockTags.SAND)
                || state.is(BlockTags.BASE_STONE_OVERWORLD)
                || state.is(BlockTags.BASE_STONE_NETHER)
                || state.is(BlockTags.TERRACOTTA)
                || state.is(BlockTags.SNOW);
    }

    private static boolean isNaturalGround(BlockState state) {
        return NATURAL_GROUND.contains(state.getBlock())
                || state.is(BlockTags.DIRT)
                || state.is(BlockTags.SAND)
                || state.is(BlockTags.BASE_STONE_OVERWORLD)
                || state.is(BlockTags.BASE_STONE_NETHER)
                || state.is(BlockTags.TERRACOTTA)
                || state.is(BlockTags.SNOW);
    }

    static boolean isFrozenSurface(BlockState state) {
        return state.is(Blocks.SNOW)
                || state.is(Blocks.SNOW_BLOCK)
                || state.is(Blocks.POWDER_SNOW)
                || state.is(Blocks.ICE)
                || state.is(Blocks.PACKED_ICE)
                || state.is(Blocks.BLUE_ICE);
    }

    /** Foliage the clearing pass is allowed to remove even when tags are not yet bound. */
    static boolean isFoliage(Block block) {
        return RoadVegetation.stalk(block)
                || block == Blocks.SHORT_GRASS
                || block == Blocks.FERN
                || block == Blocks.PALE_OAK_LEAVES
                || block == Blocks.OAK_LEAVES
                || block == Blocks.SPRUCE_LEAVES
                || block == Blocks.BIRCH_LEAVES
                || block == Blocks.JUNGLE_LEAVES
                || block == Blocks.ACACIA_LEAVES
                || block == Blocks.DARK_OAK_LEAVES
                || block == Blocks.CHERRY_LEAVES
                || block == Blocks.MANGROVE_LEAVES
                || block == Blocks.AZALEA_LEAVES
                || block == Blocks.FLOWERING_AZALEA_LEAVES;
    }

    /** Trunk blocks that may block a road sightline and are safe to clear. */
    static boolean isTrunk(Block block) {
        return block == Blocks.PALE_OAK_LOG || block == Blocks.PALE_OAK_WOOD
                || block == Blocks.OAK_LOG
                || block == Blocks.SPRUCE_LOG
                || block == Blocks.BIRCH_LOG
                || block == Blocks.JUNGLE_LOG
                || block == Blocks.ACACIA_LOG
                || block == Blocks.DARK_OAK_LOG
                || block == Blocks.CHERRY_LOG
                || block == Blocks.MANGROVE_LOG
                || block == Blocks.OAK_WOOD
                || block == Blocks.SPRUCE_WOOD
                || block == Blocks.BIRCH_WOOD
                || block == Blocks.JUNGLE_WOOD
                || block == Blocks.ACACIA_WOOD
                || block == Blocks.DARK_OAK_WOOD
                || block == Blocks.CHERRY_WOOD
                || block == Blocks.MANGROVE_WOOD;
    }

    private static boolean isUnbreakable(BlockState state) {
        return state.getBlock() == Blocks.BEDROCK
                || state.getBlock() == Blocks.BARRIER
                || state.is(BlockTags.WITHER_IMMUNE)
                || state.is(BlockTags.DRAGON_IMMUNE);
    }

    static boolean write(
            LevelAccessor level,
            RoadPlacementSnapshot snapshot,
            ChunkBounds bounds,
            List<ProtectedBox> additionalProtection,
            BlockPos pos,
            BlockState state
    ) {
        var border = level.getWorldBorder();
        if (!isWritable(bounds, snapshot, additionalProtection, pos)
                || border != null && !border.isWithinBounds(pos)) {
            return false;
        }
        int minY = level.getMinY();
        if (pos.getY() < minY || pos.getY() >= minY + level.getHeight()) {
            return false;
        }
        return level.setBlock(pos, state, ROAD_FLAGS);
    }

    private static void clearAbove(
            LevelAccessor level,
            RoadPlacementSnapshot snapshot,
            ChunkBounds bounds,
            List<ProtectedBox> additionalProtection,
            BlockPos origin,
            int height
    ) {
        for (int offset = 1; offset <= height; offset++) {
            BlockPos pos = origin.above(offset);
            if (!isWritable(bounds, snapshot, additionalProtection, pos)) {
                continue;
            }
            BlockState state = level.getBlockState(pos);
            if (!state.isAir() && canReshape(state)) {
                RoadVegetation.clear(level, snapshot, bounds, additionalProtection, pos, state);
                write(level, snapshot, bounds, additionalProtection, pos, Blocks.AIR.defaultBlockState());
            }
        }
    }

    private static void clearElevatedRoadRemnants(
            LevelAccessor level,
            RoadPlacementSnapshot snapshot,
            ChunkBounds bounds,
            List<ProtectedBox> additionalProtection,
            BlockPos ground, int remnantTop
    ) {
        for (int y = remnantTop; y > ground.getY(); y--) {
            BlockPos remnant = new BlockPos(ground.getX(), y, ground.getZ());
            if (!isWritable(bounds, snapshot, additionalProtection, remnant)) {
                continue;
            }
            BlockState state = level.getBlockState(remnant);
            if (RoadPalette.isRoadRemnant(state) && !state.hasBlockEntity()) {
                write(level, snapshot, bounds, additionalProtection, remnant,
                        Blocks.AIR.defaultBlockState());
            }
        }
    }

    private static void addBridgeCrossBeam(
            LevelAccessor level,
            RoadPlacementSnapshot snapshot,
            ChunkBounds bounds,
            List<ProtectedBox> additionalProtection,
            BlockPos levelPos,
            PathDirection lateral,
            int minimum,
            int maximum,
            Block material
    ) {
        for (int offset = minimum; offset <= maximum; offset++) {
            BlockPos beam = levelPos.offset(
                    lateral.dx() * offset,
                    0,
                    lateral.dz() * offset
            );
            addBridgeStructure(
                    level,
                    snapshot,
                    bounds,
                    additionalProtection,
                    beam,
                    material
            );
        }
    }

    private static void addBridgeArchRibs(
            LevelAccessor level,
            RoadPlacementSnapshot snapshot,
            ChunkBounds bounds,
            List<ProtectedBox> additionalProtection,
            BlockPos edgeDeck,
            int depth,
            RoadPalette.BridgeStyle style
    ) {
        boolean timber = style.rail().defaultBlockState().is(BlockTags.FENCES);
        depth = Math.clamp(depth, 2, 3);
        for (int offset = 1; offset <= depth; offset++) {
            Block material = !timber || offset == depth || Math.floorMod(offset, 2) == 1
                    ? style.brace()
                    : style.rail();
            addBridgeStructure(
                    level,
                    snapshot,
                    bounds,
                    additionalProtection,
                    edgeDeck.below(offset),
                    material
            );
        }
    }

    private static void addBridgeStructure(
            LevelAccessor level,
            RoadPlacementSnapshot snapshot,
            ChunkBounds bounds,
            List<ProtectedBox> additionalProtection,
            BlockPos pos,
            Block material
    ) {
        if (!isWritable(bounds, snapshot, additionalProtection, pos)) {
            return;
        }
        BlockState state = level.getBlockState(pos);
        if (state.getFluidState().getType() == Fluids.WATER
                || state.isAir()
                || state.canBeReplaced()
                || RoadPalette.isRoadRemnant(state)) {
            write(level, snapshot, bounds, additionalProtection, pos,
                    material.defaultBlockState());
        }
    }

    private static void addBridgeRail(
            LevelAccessor level,
            RoadPlacementSnapshot snapshot,
            ChunkBounds bounds,
            List<ProtectedBox> additionalProtection,
            BlockPos pos,
            RoadPalette.BridgeStyle style
    ) {
        if (!isWritable(bounds, snapshot, additionalProtection, pos)) {
            return;
        }
        BlockState state = level.getBlockState(pos);
        if (state.isAir() || state.canBeReplaced()) {
            write(level, snapshot, bounds, additionalProtection, pos,
                    style.rail().defaultBlockState());
        }
    }

    private static void addBridgePost(
            LevelAccessor level,
            RoadPlacementSnapshot snapshot,
            ChunkBounds bounds,
            List<ProtectedBox> additionalProtection,
            BlockPos pos,
            RoadPalette.BridgeStyle style
    ) {
        if (!isWritable(bounds, snapshot, additionalProtection, pos)) {
            return;
        }
        BlockState state = level.getBlockState(pos);
        if (state.isAir() || state.canBeReplaced()) {
            write(level, snapshot, bounds, additionalProtection, pos,
                    style.post().defaultBlockState());
        }
    }

    private static void addBridgeLantern(
            LevelAccessor level,
            RoadPlacementSnapshot snapshot,
            ChunkBounds bounds,
            List<ProtectedBox> additionalProtection,
            BlockPos pos,
            Block light
    ) {
        if (!isWritable(bounds, snapshot, additionalProtection, pos)) {
            return;
        }
        BlockState state = level.getBlockState(pos);
        if (state.isAir() || state.canBeReplaced()) {
            write(level, snapshot, bounds, additionalProtection, pos,
                    light.defaultBlockState());
        }
    }

    private static void addSupport(
            LevelAccessor level,
            RoadPlacementSnapshot snapshot,
            ChunkBounds bounds,
            List<ProtectedBox> additionalProtection,
            BlockPos pos,
            RoadPalette.BridgeStyle style
    ) {
        if (!bounds.contains(pos.getX(), pos.getZ())) return;
        int depth = 0;
        int limit = pos.getY() - level.getMinY();
        while (depth < limit) {
            BlockPos support = pos.below(depth + 1);
            if (!isWritable(bounds, snapshot, additionalProtection, support)) {
                break;
            }
            BlockState state = level.getBlockState(support);
            boolean solid = state.isFaceSturdy(level, support, Direction.UP);
            if (solid && isNaturalGround(state)) break;
            if (isBridgeMaterial(state, style) || state.is(style.rail())) {
                depth++;
                continue;
            }
            if (solid) {
                break;
            }
            if (state.hasBlockEntity()
                    || !canReshape(state)
                    && state.getFluidState().getType() != Fluids.WATER
                    ) {
                break;
            }
            depth++;
        }
        for (int offset = 1; offset <= depth; offset++) {
            BlockPos support = pos.below(offset);
            Block material = offset >= depth - 1 ? style.pierBase() : style.support();
            write(level, snapshot, bounds, additionalProtection, support,
                    material.defaultBlockState());
        }
    }

    private static boolean isBridgeMaterial(
            BlockState state,
            RoadPalette.BridgeStyle style
    ) {
        return state.is(style.support())
                || state.is(style.beam())
                || state.is(style.pierBase())
                || state.is(style.brace());
    }

    private static void addFoundation(
            LevelAccessor level,
            RoadPlacementSnapshot snapshot,
            ChunkBounds bounds,
            List<ProtectedBox> additionalProtection,
            BlockPos pos
    ) {
        for (int depth = 0; depth < 64; depth++) {
            BlockPos support = pos.below(depth + 1);
            if (!isWritable(bounds, snapshot, additionalProtection, support)) {
                break;
            }
            BlockState state = level.getBlockState(support);
            if (state.isFaceSturdy(level, support, Direction.UP)) {
                break;
            }
            if (state.hasBlockEntity() || !canReshape(state)) {
                break;
            }
            write(level, snapshot, bounds, additionalProtection, support,
                    Blocks.COBBLESTONE.defaultBlockState());
        }
    }

    private static RoadNode offset(RoadNode node, int dx, int dz) {
        return new RoadNode(node.x() + dx, node.y(), node.z() + dz, node.kind());
    }
}
