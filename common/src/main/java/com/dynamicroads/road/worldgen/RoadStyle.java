package com.dynamicroads.road.worldgen;

import com.dynamicroads.road.RoadConfig;
import com.dynamicroads.road.graph.RoadPlacementSnapshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import static net.minecraft.world.level.block.Blocks.*;

enum RoadStyle {
    TRAIL(DIRT_PATH, COARSE_DIRT, COBBLESTONE, GRAVEL),
    FOREST(DIRT_PATH, ROOTED_DIRT, COARSE_DIRT, MOSS_BLOCK),
    VILLAGE(DIRT_PATH, GRAVEL, COBBLESTONE, COARSE_DIRT),
    STONE_ROAD(STONE_BRICKS, SMOOTH_STONE, ANDESITE, COBBLESTONE),
    GRAVEL_ROAD(GRAVEL, COARSE_DIRT, COBBLESTONE, DIRT_PATH),
    RED_BRICK(BRICKS, GRANITE, POLISHED_GRANITE, COARSE_DIRT, BRICK_STAIRS, BRICK_SLAB),
    MEDIEVAL(COBBLESTONE, MOSSY_COBBLESTONE, STONE_BRICKS, PACKED_MUD),
    MOUNTAIN(STONE, ANDESITE, GRAVEL, COARSE_DIRT, STONE_STAIRS, STONE_SLAB),
    CLIFFSIDE(STONE_BRICKS, COBBLESTONE, ANDESITE, STONE),
    CAVE(COBBLED_DEEPSLATE, TUFF, GRAVEL, DEEPSLATE, COBBLED_DEEPSLATE_STAIRS, COBBLED_DEEPSLATE_SLAB),
    DESERT(CUT_SANDSTONE, SANDSTONE, DYED_TERRACOTTA.pick(DyeColor.ORANGE), SAND, SANDSTONE_STAIRS, SANDSTONE_SLAB),
    DESERT_RUIN(SMOOTH_SANDSTONE, CUT_SANDSTONE, ACACIA_PLANKS, TERRACOTTA, SANDSTONE_STAIRS, SANDSTONE_SLAB),
    BADLANDS(CUT_RED_SANDSTONE, RED_SANDSTONE, DYED_TERRACOTTA.pick(DyeColor.ORANGE), TERRACOTTA, RED_SANDSTONE_STAIRS, RED_SANDSTONE_SLAB),
    SWAMP(MANGROVE_PLANKS, PACKED_MUD, MOSS_BLOCK, MUD, MANGROVE_STAIRS, MANGROVE_SLAB),
    MUD_BRICK(MUD_BRICKS, MANGROVE_PLANKS, MOSS_BLOCK, MUD, MUD_BRICK_STAIRS, MUD_BRICK_SLAB),
    RUIN(MOSSY_COBBLESTONE, CRACKED_STONE_BRICKS, GRAVEL, MOSS_BLOCK),
    TAIGA(PODZOL, COARSE_DIRT, MOSSY_COBBLESTONE, MOSS_BLOCK, SPRUCE_STAIRS, SPRUCE_SLAB),
    DARK_FOREST(PACKED_MUD, STRIPPED_DARK_OAK_LOG, MUDDY_MANGROVE_ROOTS, MOSS_BLOCK, DARK_OAK_STAIRS, DARK_OAK_SLAB),
    ICE(BLUE_ICE, PACKED_ICE, PACKED_ICE, SNOW_BLOCK),
    BOARDWALK(OAK_PLANKS, STRIPPED_OAK_LOG, OAK_PLANKS, OAK_PLANKS, OAK_STAIRS, OAK_SLAB),
    CHERRY(CHERRY_PLANKS, STONE_BRICKS, STRIPPED_CHERRY_WOOD, STRIPPED_CHERRY_LOG, CHERRY_STAIRS, CHERRY_SLAB),
    BAMBOO_WALK(BAMBOO_MOSAIC, BAMBOO_PLANKS, BAMBOO_BLOCK, MOSS_BLOCK, BAMBOO_MOSAIC_STAIRS, BAMBOO_MOSAIC_SLAB),
    COTTAGE(DIRT_PATH, MOSSY_COBBLESTONE, COARSE_DIRT, GRASS_BLOCK, MOSSY_COBBLESTONE_STAIRS, MOSSY_COBBLESTONE_SLAB),
    MODERN(CONCRETE.pick(DyeColor.LIGHT_GRAY), POLISHED_ANDESITE, SMOOTH_STONE, ANDESITE, POLISHED_ANDESITE_STAIRS, POLISHED_ANDESITE_SLAB),
    FARM(DIRT_PATH, OAK_PLANKS, SPRUCE_PLANKS, COARSE_DIRT, OAK_STAIRS, OAK_SLAB),
    ANCIENT(STONE, NETHER_BRICKS, DARK_PRISMARINE, STONE_BRICKS),
    CABIN(SPRUCE_PLANKS, STRIPPED_SPRUCE_LOG, STONE, STRIPPED_SPRUCE_WOOD, SPRUCE_STAIRS, SPRUCE_SLAB),
    NETHER_TRAIL(NETHERRACK, NETHER_BRICKS, CRIMSON_NYLIUM, BASALT, NETHER_BRICK_STAIRS, NETHER_BRICK_SLAB),
    NETHER_ROAD(BLACKSTONE, POLISHED_BLACKSTONE, NETHER_BRICKS, BASALT, BLACKSTONE_STAIRS, BLACKSTONE_SLAB);

    private static final Map<String, RoadStyle> styles = new HashMap<>();
    static {
        for (RoadStyle style : values()) styles.put(style.name().toLowerCase(Locale.ROOT), style);
    }

    private final Block main, secondary, accent, edge, stairs, slab;

    RoadStyle(Block main, Block secondary, Block accent, Block edge) {
        this(main, secondary, accent, edge, STONE_BRICK_STAIRS, STONE_BRICK_SLAB);
    }

    RoadStyle(Block main, Block secondary, Block accent, Block edge, Block stairs, Block slab) {
        this.main = main;
        this.secondary = secondary;
        this.accent = accent;
        this.edge = edge;
        this.stairs = stairs;
        this.slab = slab;
    }

    static String biome(LevelReader level, BlockPos pos) {
        return level.getBiome(pos).unwrapKey().map(key -> key.identifier().getPath()).orElse("");
    }

    static RoadStyle select(String biome, BlockPos town) {
        RoadStyle forced = styles.get(RoadConfig.get().roadStyle);
        if (forced != null) return forced;
        if (biome.contains("badlands")) return BADLANDS;
        if (biome.endsWith("desert")) return town == null ? DESERT : DESERT_RUIN;
        if (biome.contains("swamp")) return town == null ? SWAMP : MUD_BRICK;
        if (biome.contains("cherry")) return CHERRY;
        if (biome.contains("bamboo")) return BAMBOO_WALK;
        if (biome.contains("caves") || biome.equals("deep_dark")) return CAVE;
        if (biome.contains("frozen") || biome.equals("ice_spikes")) return ICE;
        if (biome.contains("river") || biome.contains("beach") || biome.contains("ocean")) return BOARDWALK;
        if (town != null) {
            int seed = (town.getX() >> 4) * 73428767 ^ (town.getZ() >> 4) * 912931;
            return switch (Math.floorMod(seed ^ (seed >>> 16), 6)) {
                case 0 -> GRAVEL_ROAD;
                case 1 -> RED_BRICK;
                case 2 -> VILLAGE;
                case 3 -> MEDIEVAL;
                default -> STONE_ROAD;
            };
        }
        if (biome.contains("taiga") || biome.equals("grove")) return TAIGA;
        if (biome.contains("dark_forest") || biome.equals("pale_garden")) return DARK_FOREST;
        if (biome.contains("forest") || biome.contains("jungle")) return FOREST;
        if (biome.contains("peaks") || biome.contains("windswept") || biome.contains("slopes")) return MOUNTAIN;
        return TRAIL;
    }

    Block mix(int roll, boolean verge) {
        if (verge) return roll < 50 ? main : roll < 80 ? secondary : roll < 95 ? edge : accent;
        return roll < 70 ? main : roll < 90 ? secondary : accent;
    }

    record Grade(Direction uphill, boolean slab, boolean landing) {}

    static BlockState paving(LevelReader level, BlockPos pos, RoadPlacementSnapshot snapshot, Grade grade, boolean verge) {
        RoadStyle style = select(biome(level, pos), snapshot.nearbyTown(pos));
        if (grade.slab()) return style.slab.defaultBlockState();
        if (grade.uphill() != null) return style.stairs.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, grade.uphill());
        int roll = Math.floorMod(pos.getX() * 31 + pos.getZ() * 17, 100);
        return style.mix(roll, verge).defaultBlockState();
    }
}
