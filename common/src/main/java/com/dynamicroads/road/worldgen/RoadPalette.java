package com.dynamicroads.road.worldgen;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

public final class RoadPalette {
    private static final TagKey<Biome> IS_DESERT =
            TagKey.create(Registries.BIOME, Identifier.withDefaultNamespace("is_desert"));
    private static final TagKey<Biome> IS_BADLANDS =
            TagKey.create(Registries.BIOME, Identifier.withDefaultNamespace("is_badlands"));
    private static final TagKey<Biome> IS_TAIGA =
            TagKey.create(Registries.BIOME, Identifier.withDefaultNamespace("is_taiga"));
    private static final TagKey<Biome> IS_FOREST =
            TagKey.create(Registries.BIOME, Identifier.withDefaultNamespace("is_forest"));
    private static final TagKey<Biome> IS_JUNGLE =
            TagKey.create(Registries.BIOME, Identifier.withDefaultNamespace("is_jungle"));
    private static final TagKey<Biome> IS_MOUNTAIN =
            TagKey.create(Registries.BIOME, Identifier.withDefaultNamespace("is_mountain"));

    record BridgeStyle(
            Block deck,
            Block edgeDeck,
            Block rail,
            Block post,
            Block support,
            Block beam,
            Block pierBase,
            Block brace
    ) {
    }

    static final BridgeStyle OAK_BRIDGE = new BridgeStyle(
            Blocks.OAK_PLANKS,
            Blocks.DARK_OAK_PLANKS,
            Blocks.OAK_FENCE,
            Blocks.OAK_LOG,
            Blocks.OAK_LOG,
            Blocks.STRIPPED_OAK_LOG,
            Blocks.COBBLESTONE,
            Blocks.STRIPPED_OAK_LOG
    );
    static final BridgeStyle SPRUCE_BRIDGE = new BridgeStyle(
            Blocks.SPRUCE_PLANKS,
            Blocks.DARK_OAK_PLANKS,
            Blocks.SPRUCE_FENCE,
            Blocks.STRIPPED_SPRUCE_LOG,
            Blocks.STRIPPED_SPRUCE_LOG,
            Blocks.STRIPPED_DARK_OAK_LOG,
            Blocks.COBBLESTONE,
            Blocks.STRIPPED_DARK_OAK_LOG
    );
    static final BridgeStyle STONE_BRIDGE = new BridgeStyle(
            Blocks.STONE_BRICKS,
            Blocks.CHISELED_STONE_BRICKS,
            Blocks.COBBLESTONE_WALL,
            Blocks.CHISELED_STONE_BRICKS,
            Blocks.STONE_BRICKS,
            Blocks.CHISELED_STONE_BRICKS,
            Blocks.STONE_BRICKS,
            Blocks.STONE_BRICKS
    );
    static final BridgeStyle MOSSY_BRIDGE = new BridgeStyle(
            Blocks.MOSSY_STONE_BRICKS,
            Blocks.MOSSY_COBBLESTONE,
            Blocks.MOSSY_COBBLESTONE_WALL,
            Blocks.MOSSY_STONE_BRICKS,
            Blocks.MOSSY_COBBLESTONE,
            Blocks.MOSSY_STONE_BRICKS,
            Blocks.MOSSY_COBBLESTONE,
            Blocks.MOSSY_STONE_BRICKS
    );
    static final BridgeStyle SANDSTONE_BRIDGE = new BridgeStyle(
            Blocks.CUT_SANDSTONE,
            Blocks.SMOOTH_SANDSTONE,
            Blocks.SANDSTONE_WALL,
            Blocks.CHISELED_SANDSTONE,
            Blocks.CUT_SANDSTONE,
            Blocks.CHISELED_SANDSTONE,
            Blocks.CUT_SANDSTONE,
            Blocks.CUT_SANDSTONE
    );
    static final BridgeStyle RED_ROCK_BRIDGE = new BridgeStyle(
            Blocks.CUT_RED_SANDSTONE,
            Blocks.SMOOTH_RED_SANDSTONE,
            Blocks.RED_SANDSTONE_WALL,
            Blocks.CHISELED_RED_SANDSTONE,
            Blocks.CUT_RED_SANDSTONE,
            Blocks.CHISELED_RED_SANDSTONE,
            Blocks.CUT_RED_SANDSTONE,
            Blocks.CUT_RED_SANDSTONE
    );

    static BridgeStyle regionalStyle(String biome, BridgeStyle fallback) {
        if (biome.contains("taiga")) return SPRUCE_BRIDGE;
        if (biome.equals("desert") || biome.endsWith("_desert")) return SANDSTONE_BRIDGE;
        if (biome.contains("badlands")) {
            return new BridgeStyle(Blocks.CUT_RED_SANDSTONE, Blocks.SMOOTH_RED_SANDSTONE,
                    Blocks.RED_SANDSTONE_WALL, Blocks.CHISELED_RED_SANDSTONE, Blocks.TERRACOTTA,
                    Blocks.CHISELED_RED_SANDSTONE, Blocks.RED_SANDSTONE, Blocks.TERRACOTTA);
        }
        if (biome.contains("jungle") || biome.contains("swamp")) {
            return new BridgeStyle(Blocks.BAMBOO_PLANKS, Blocks.MANGROVE_PLANKS,
                    Blocks.MANGROVE_FENCE, Blocks.STRIPPED_MANGROVE_LOG, Blocks.MANGROVE_LOG,
                    Blocks.MANGROVE_PLANKS, Blocks.MOSSY_COBBLESTONE, Blocks.BAMBOO_MOSAIC);
        }
        if (biome.contains("dark_forest")) {
            return new BridgeStyle(Blocks.DARK_OAK_PLANKS, Blocks.DEEPSLATE_BRICKS,
                    Blocks.DARK_OAK_FENCE, Blocks.CHISELED_DEEPSLATE, Blocks.DEEPSLATE_BRICKS,
                    Blocks.STRIPPED_DARK_OAK_LOG, Blocks.COBBLED_DEEPSLATE, Blocks.DEEPSLATE_TILES);
        }
        if (biome.contains("plains") || biome.contains("meadow")) {
            return new BridgeStyle(Blocks.STONE_BRICKS, Blocks.CHISELED_STONE_BRICKS,
                    Blocks.STONE_BRICK_WALL, Blocks.CHISELED_STONE_BRICKS, Blocks.ANDESITE,
                    Blocks.POLISHED_ANDESITE, Blocks.COBBLESTONE, Blocks.STONE_BRICKS);
        }
        if (biome.contains("forest")) return MOSSY_BRIDGE;
        if (biome.contains("savanna") || biome.contains("beach")) return OAK_BRIDGE;
        if (biome.contains("peak") || biome.contains("mountain")) return STONE_BRIDGE;
        return fallback == SANDSTONE_BRIDGE || fallback == RED_ROCK_BRIDGE ? STONE_BRIDGE : fallback;
    }

    private RoadPalette() {
    }

    static BridgeStyle bridgeStyle(LevelReader level, BlockPos pos) {
        Holder<Biome> biome = level.getBiome(pos);
        if (biome.is(IS_BADLANDS)) {
            return RED_ROCK_BRIDGE;
        }
        if (biome.is(IS_DESERT) || biome.is(Biomes.DESERT)) {
            return SANDSTONE_BRIDGE;
        }
        if (biome.is(IS_TAIGA)) {
            return SPRUCE_BRIDGE;
        }
        if (biome.is(IS_MOUNTAIN)) {
            return STONE_BRIDGE;
        }
        if (biome.is(IS_FOREST) || biome.is(IS_JUNGLE)) {
            return MOSSY_BRIDGE;
        }
        return OAK_BRIDGE;
    }

    static BlockState shoulder(LevelReader level, BlockPos pos, boolean retaining) {
        Holder<Biome> biome = level.getBiome(pos);
        if (biome.is(IS_BADLANDS)) return Blocks.TERRACOTTA.defaultBlockState();
        if (biome.is(IS_DESERT) || biome.is(Biomes.DESERT)) return Blocks.SANDSTONE.defaultBlockState();
        if (retaining) return (biome.is(IS_JUNGLE) ? Blocks.MOSSY_COBBLESTONE : Blocks.COBBLESTONE)
                .defaultBlockState();
        if (biome.is(IS_TAIGA)) return Blocks.PODZOL.defaultBlockState();
        if (biome.is(IS_FOREST) || biome.is(IS_JUNGLE)) {
            return (Math.floorMod(pos.getX() + pos.getZ(), 3) == 0 ? Blocks.MOSS_BLOCK : Blocks.GRASS_BLOCK).defaultBlockState();
        }
        return (Math.floorMod(pos.getX() * 31 + pos.getZ(), 3) == 0
                ? Blocks.GRAVEL : Blocks.COARSE_DIRT).defaultBlockState();
    }

    public static boolean isExistingStreet(BlockState state) {
        return state.is(Blocks.DIRT_PATH)
                || state.is(Blocks.COARSE_DIRT)
                || state.is(Blocks.COBBLESTONE)
                || state.is(Blocks.MOSSY_COBBLESTONE)
                || state.is(Blocks.SMOOTH_SANDSTONE)
                || state.is(Blocks.CUT_SANDSTONE)
                || state.is(Blocks.SANDSTONE)
                || state.is(Blocks.RED_SANDSTONE)
                || state.is(Blocks.CUT_RED_SANDSTONE)
                || state.is(Blocks.SMOOTH_RED_SANDSTONE)
                || state.is(Blocks.PODZOL)
                || state.is(Blocks.GRAVEL)
                || state.is(Blocks.STONE_BRICKS)
                || state.is(Blocks.MOSSY_STONE_BRICKS)
                || state.is(Blocks.OAK_PLANKS)
                || state.is(Blocks.SPRUCE_PLANKS);
    }

    static boolean isBridgeDeck(BlockState state) {
        return state.is(Blocks.OAK_PLANKS)
                || state.is(Blocks.BAMBOO_PLANKS)
                || state.is(Blocks.MANGROVE_PLANKS)
                || state.is(Blocks.DEEPSLATE_BRICKS)
                || state.is(Blocks.DARK_OAK_PLANKS)
                || state.is(Blocks.SPRUCE_PLANKS)
                || state.is(Blocks.STONE_BRICKS)
                || state.is(Blocks.CHISELED_STONE_BRICKS)
                || state.is(Blocks.MOSSY_STONE_BRICKS)
                || state.is(Blocks.MOSSY_COBBLESTONE)
                || state.is(Blocks.CUT_SANDSTONE)
                || state.is(Blocks.SMOOTH_SANDSTONE)
                || state.is(Blocks.CHISELED_SANDSTONE)
                || state.is(Blocks.CUT_RED_SANDSTONE)
                || state.is(Blocks.SMOOTH_RED_SANDSTONE)
                || state.is(Blocks.CHISELED_RED_SANDSTONE);
    }

    static boolean isRoadRemnant(BlockState state) {
        return isExistingStreet(state)
                || state.is(net.minecraft.tags.BlockTags.FENCES)
                || state.is(net.minecraft.tags.BlockTags.WALLS)
                || state.is(Blocks.LANTERN);
    }
}
