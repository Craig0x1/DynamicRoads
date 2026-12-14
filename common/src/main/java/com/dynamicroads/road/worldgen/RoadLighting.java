package com.dynamicroads.road.worldgen;

import com.dynamicroads.road.graph.RoadNode;
import com.dynamicroads.road.graph.RoadPlacementSnapshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.CrossCollisionBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.Half;

import java.util.LinkedHashMap;
import java.util.Map;

import static net.minecraft.world.level.block.Blocks.*;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.*;

record RoadLighting(Timber timber, Block base, Block wall, Block light, Design preferred) {
    enum Design { TWIN, BRACKET, WAYMARKER, GABLE, HOOK, BOX }

    enum Timber {
        OAK(OAK_FENCE, OAK_TRAPDOOR, OAK_SLAB, OAK_STAIRS, OAK_LOG),
        SPRUCE(SPRUCE_FENCE, SPRUCE_TRAPDOOR, SPRUCE_SLAB, SPRUCE_STAIRS, SPRUCE_LOG),
        BIRCH(BIRCH_FENCE, BIRCH_TRAPDOOR, BIRCH_SLAB, BIRCH_STAIRS, BIRCH_LOG),
        DARK(DARK_OAK_FENCE, DARK_OAK_TRAPDOOR, DARK_OAK_SLAB, DARK_OAK_STAIRS, DARK_OAK_LOG),
        ACACIA(ACACIA_FENCE, ACACIA_TRAPDOOR, ACACIA_SLAB, ACACIA_STAIRS, ACACIA_LOG),
        CHERRY(CHERRY_FENCE, CHERRY_TRAPDOOR, CHERRY_SLAB, CHERRY_STAIRS, CHERRY_LOG),
        BAMBOO(BAMBOO_FENCE, BAMBOO_TRAPDOOR, BAMBOO_SLAB, BAMBOO_STAIRS, BAMBOO_BLOCK),
        JUNGLE(JUNGLE_FENCE, JUNGLE_TRAPDOOR, JUNGLE_SLAB, JUNGLE_STAIRS, JUNGLE_LOG),
        MANGROVE(MANGROVE_FENCE, MANGROVE_TRAPDOOR, MANGROVE_SLAB, MANGROVE_STAIRS, MANGROVE_LOG),
        WARPED(WARPED_FENCE, WARPED_TRAPDOOR, WARPED_SLAB, WARPED_STAIRS, WARPED_STEM),
        CRIMSON(CRIMSON_FENCE, CRIMSON_TRAPDOOR, CRIMSON_SLAB, CRIMSON_STAIRS, CRIMSON_STEM);

        final Block fence, shutter, slab, stair, log;

        Timber(Block fence, Block shutter, Block slab, Block stair, Block log) {
            this.fence = fence;
            this.shutter = shutter;
            this.slab = slab;
            this.stair = stair;
            this.log = log;
        }
    }

    static RoadLighting select(String biome, RoadStyle style) {
        if (style == RoadStyle.NETHER_TRAIL || style == RoadStyle.NETHER_ROAD)
            return new RoadLighting(biome.contains("warped") ? Timber.WARPED : Timber.CRIMSON,
                    CHISELED_POLISHED_BLACKSTONE, POLISHED_BLACKSTONE_WALL, SOUL_LANTERN, Design.BRACKET);
        if (biome.contains("desert"))
            return new RoadLighting(Timber.BIRCH, CHISELED_SANDSTONE, SANDSTONE_WALL, LANTERN, Design.GABLE);
        if (biome.contains("badlands"))
            return new RoadLighting(Timber.ACACIA, CHISELED_RED_SANDSTONE, RED_SANDSTONE_WALL, LANTERN, Design.BRACKET);
        if (biome.contains("snow") || biome.contains("frozen") || style == RoadStyle.ICE)
            return new RoadLighting(Timber.SPRUCE, COBBLESTONE, STONE_BRICK_WALL, LANTERN, Design.HOOK);
        if (biome.contains("taiga"))
            return new RoadLighting(Timber.SPRUCE, COBBLESTONE, STONE_BRICK_WALL, LANTERN, Design.BOX);
        if (biome.contains("swamp") || biome.contains("jungle")) {
            Timber wood = biome.contains("swamp") ? Timber.MANGROVE : biome.contains("bamboo") ? Timber.BAMBOO : Timber.JUNGLE;
            return new RoadLighting(wood, MOSSY_COBBLESTONE, MOSSY_COBBLESTONE_WALL, LANTERN, Design.BOX);
        }
        if (biome.contains("cherry") || biome.contains("birch"))
            return new RoadLighting(biome.contains("cherry") ? Timber.CHERRY : Timber.BIRCH,
                    CALCITE, DIORITE_WALL, LANTERN, Design.GABLE);
        if (style == RoadStyle.CAVE || biome.contains("dark_forest"))
            return new RoadLighting(Timber.DARK, DEEPSLATE_BRICKS, DEEPSLATE_BRICK_WALL,
                    style == RoadStyle.CAVE ? SOUL_LANTERN : LANTERN, Design.BRACKET);
        if (biome.contains("savanna"))
            return new RoadLighting(Timber.ACACIA, TERRACOTTA, BRICK_WALL, LANTERN, Design.BRACKET);
        if (style == RoadStyle.MOUNTAIN || style == RoadStyle.CLIFFSIDE)
            return new RoadLighting(Timber.SPRUCE, ANDESITE, ANDESITE_WALL, LANTERN, Design.HOOK);
        if (style == RoadStyle.STONE_ROAD || style == RoadStyle.MEDIEVAL || style == RoadStyle.RED_BRICK || style == RoadStyle.MODERN)
            return new RoadLighting(Timber.SPRUCE, CHISELED_STONE_BRICKS, STONE_BRICK_WALL, LANTERN, Design.BRACKET);
        return new RoadLighting(Timber.OAK, COBBLESTONE, COBBLESTONE_WALL, LANTERN, Design.TWIN);
    }

    static boolean onPostGrid(int along) {
        return Math.floorMod(along - 8, 16) == 0;
    }

    static int spacing(int along, RoadNode node, RoadPlacementSnapshot snapshot) {
        if (!onPostGrid(along)) return 0;
        BlockPos town = snapshot.nearestTown(node.pos(), 320);
        if (town == null) return 128;
        int dx = town.getX() - node.x();
        int dz = town.getZ() - node.z();
        int squared = dx * dx + dz * dz;
        return squared <= 96 * 96 ? 16 : squared <= 192 * 192 ? 32 : 64;
    }

    static int postSide(int along, int spacing) {
        if (spacing == 0 || (along - 8) % spacing != 0) return -1;
        return ((along - 8) / spacing) & 1;
    }

    Design design(BlockPos ground, int spacing) {
        if (spacing >= 64) return Design.HOOK;
        int seed = ground.getX() * 73428767 ^ ground.getZ() * 912931;
        return switch (Math.floorMod(seed ^ (seed >>> 16), 6)) {
            case 0 -> spacing == 16 ? Design.WAYMARKER : Design.HOOK;
            case 1 -> preferred == Design.HOOK ? Design.BOX : Design.HOOK;
            case 2 -> preferred == Design.BRACKET ? Design.TWIN : Design.BRACKET;
            default -> preferred;
        };
    }

    Map<BlockPos, BlockState> build(Design design, BlockPos ground, Direction towardRoad) {
        Map<BlockPos, BlockState> parts = new LinkedHashMap<>();
        Direction along = towardRoad.getClockWise();
        BlockState fence = timber.fence.defaultBlockState();
        BlockState roof = timber.shutter.defaultBlockState();
        BlockState hanging = light.defaultBlockState().setValue(HANGING, true);
        int height = switch (design) {
            case TWIN, HOOK -> 5;
            case BRACKET, GABLE, WAYMARKER -> 6;
            case BOX -> 4;
        };
        for (int step = 1; step <= height; step++) parts.put(ground.above(step), fence);
        if (design != Design.HOOK) {
            parts.put(ground.above(), base.defaultBlockState());
            parts.put(ground.above(2), wall.defaultBlockState());
        }
        BlockPos top = ground.above(height);
        switch (design) {
            case TWIN, GABLE -> {
                boolean twin = design == Design.TWIN;
                parts.put(top, (twin ? wall : timber.log).defaultBlockState());
                parts.put(top.above(), (twin && wall == COBBLESTONE_WALL ? COBBLESTONE_SLAB : timber.slab).defaultBlockState());
                for (Direction side : new Direction[]{along, along.getOpposite()}) {
                    BlockPos arm = top.relative(side);
                    parts.put(arm.above(), roof);
                    parts.put(arm, twin ? GRINDSTONE.defaultBlockState().setValue(ATTACH_FACE, AttachFace.CEILING)
                            .setValue(HORIZONTAL_FACING, towardRoad) : connected(fence, side.getOpposite()));
                    parts.put(arm.below(), hanging);
                }
            }
            case BRACKET -> {
                parts.put(top.below(2), wall.defaultBlockState());
                parts.put(top.below(), timber.stair.defaultBlockState().setValue(HALF, Half.TOP)
                        .setValue(HORIZONTAL_FACING, towardRoad.getOpposite()));
                parts.put(top, roof);
                BlockPos elbow = top.relative(towardRoad);
                parts.put(elbow, timber.slab.defaultBlockState());
                parts.put(elbow.below(), fence);
                BlockPos tip = elbow.relative(towardRoad);
                parts.put(tip, roof);
                parts.put(tip.below(), IRON_CHAIN.defaultBlockState());
                parts.put(tip.below(2), hanging);
            }
            case WAYMARKER -> {
                parts.put(top.above(), FLOWER_POT.defaultBlockState());
                for (Direction side : new Direction[]{along, along.getOpposite()}) {
                    BlockPos joint = side == along ? top : top.below();
                    parts.put(joint, connected(fence, side));
                    BlockPos blade = joint.relative(side);
                    parts.put(blade, timber.log.defaultBlockState().setValue(AXIS, side.getAxis()));
                    parts.put(blade.above(), roof);
                    parts.put(blade.relative(towardRoad), SPRUCE_WALL_SIGN.defaultBlockState()
                            .setValue(HORIZONTAL_FACING, towardRoad));
                    BlockPos tip = blade.relative(side);
                    parts.put(tip, connected(fence, side.getOpposite()));
                    parts.put(tip.above(), roof);
                    parts.put(tip.below(), hanging);
                }
            }
            case HOOK -> {
                parts.put(top, connected(fence, towardRoad));
                parts.put(top.relative(towardRoad), connected(fence, towardRoad.getOpposite()));
                parts.put(top.relative(towardRoad).below(), hanging);
            }
            case BOX -> {
                parts.put(top, timber.log.defaultBlockState().setValue(AXIS, along.getAxis()));
                parts.put(top.above(), light.defaultBlockState());
                parts.put(top.above(2), roof);
                for (Direction side : Direction.Plane.HORIZONTAL) {
                    if (side != towardRoad) parts.put(top.above().relative(side), roof.setValue(OPEN, true)
                            .setValue(HORIZONTAL_FACING, side));
                }
            }
        }
        return parts;
    }

    private static BlockState connected(BlockState fence, Direction side) {
        return fence.setValue(CrossCollisionBlock.PROPERTY_BY_DIRECTION.get(side), true);
    }
}
