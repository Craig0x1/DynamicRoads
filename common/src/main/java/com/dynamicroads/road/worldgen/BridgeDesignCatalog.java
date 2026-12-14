package com.dynamicroads.road.worldgen;

import java.util.List;

/**
 * Modular bridge library derived from the bridge reference assets in the project's Bridge folder.
 *
 * <p>Each design is a repeatable assembly rather than a fixed schematic: two abutment modules,
 * optional ramp/end modules, repeated deck and rail bays, pier modules, and form-specific
 * arch/truss/roof modules. Span length therefore controls module count, never whether a design is
 * usable.
 */
final class BridgeDesignCatalog {
    enum Form {
        BEAM,
        TRESTLE,
        ARCH,
        DOUBLE_ARCH,
        VIADUCT,
        COVERED,
        ROPE,
        RUINED,
        WATCHTOWER,
        GRAND_SPAN,
        TRIUMPHAL,
        CLOISTER,
        GORGE;

        boolean masonry() {
            return switch (this) {
                case WATCHTOWER, GRAND_SPAN, TRIUMPHAL, CLOISTER, GORGE -> true;
                default -> false;
            };
        }
    }

    record Design(
            String id,
            String sourceAsset,
            RoadPalette.BridgeStyle style,
            Form form,
            int bayLength,
            int pierSpacing,
            int archDepth,
            boolean roof,
            boolean lanterns
    ) {
        Design {
            if (id == null || id.isBlank()
                    || sourceAsset == null || sourceAsset.isBlank()
                    || style == null || form == null
                    || bayLength < 1 || pierSpacing < 1 || archDepth < 0) {
                throw new IllegalArgumentException("Invalid modular bridge design");
            }
        }

        boolean ruined() {
            return this.form == Form.RUINED;
        }
    }

    private static final List<Design> DESIGNS = List.of(
            new Design("medieval_medium_arch", "Medieval-Medium-Bridge-v1_1.12.schem",
                    RoadPalette.MOSSY_BRIDGE, Form.ARCH, 6, 12, 5, false, true),
            new Design("medieval_pier_gallery", "Medieval-Pier-v1_1.21.schem",
                    RoadPalette.SPRUCE_BRIDGE, Form.VIADUCT, 5, 8, 2, false, true),
            new Design("spruce_trestle", "medieval-bridge.schem",
                    RoadPalette.SPRUCE_BRIDGE, Form.TRESTLE, 6, 9, 3, false, true),
            new Design("spruce_beam", "sprucebridge.schem",
                    RoadPalette.SPRUCE_BRIDGE, Form.BEAM, 5, 10, 0, false, false),
            new Design("mossy_stone_arch", "bridge-1.schem",
                    RoadPalette.MOSSY_BRIDGE, Form.ARCH, 7, 12, 5, false, true),
            new Design("double_stone_arch", "bridge-2.schem",
                    RoadPalette.STONE_BRIDGE, Form.DOUBLE_ARCH, 8, 14, 4, false, false),
            new Design("stone_box_beam", "bridge.schematic",
                    RoadPalette.STONE_BRIDGE, Form.BEAM, 5, 8, 1, false, false),
            new Design("stone_viaduct", "bridge2.schematic",
                    RoadPalette.STONE_BRIDGE, Form.VIADUCT, 6, 10, 3, false, true),
            new Design("sandstone_beam", "bridge3.schematic",
                    RoadPalette.SANDSTONE_BRIDGE, Form.BEAM, 6, 10, 2, false, false),
            new Design("sandstone_culvert", "bridge4.schematic",
                    RoadPalette.SANDSTONE_BRIDGE, Form.TRESTLE, 4, 7, 2, false, false),
            new Design("red_rock_buttress", "bridge5.schematic",
                    RoadPalette.RED_ROCK_BRIDGE, Form.TRESTLE, 6, 9, 3, false, true),
            new Design("decorative_spruce_walk", "decorative-brid-hdw078dp.litematic",
                    RoadPalette.SPRUCE_BRIDGE, Form.ROPE, 4, 12, 0, false, false),
            new Design("medieval_covered_arch", "medieval-bridge-c179p69k.litematic",
                    RoadPalette.MOSSY_BRIDGE, Form.COVERED, 8, 14, 5, true, true),
            new Design("puente_long_arch", "puente-super-me-zyu6w4gn.litematic",
                    RoadPalette.STONE_BRIDGE, Form.DOUBLE_ARCH, 9, 15, 5, false, true),
            new Design("simple_spruce_span", "simple-bridge-3q1vqz4d.litematic",
                    RoadPalette.SPRUCE_BRIDGE, Form.BEAM, 5, 10, 1, false, false),
            new Design("fantasy_roofed_viaduct", "fantasy-bridge.zip/Fantasy Bridge.litematic",
                    RoadPalette.MOSSY_BRIDGE, Form.VIADUCT, 10, 18, 6, true, true),
            new Design("old_ruined_arch", "old-bridge.zip/Old_bridge.schem",
                    RoadPalette.MOSSY_BRIDGE, Form.RUINED, 7, 11, 4, false, false),
            new Design("stonebridge_arch", "stonebridge.zip/stonebridge.litematic",
                    RoadPalette.STONE_BRIDGE, Form.ARCH, 8, 13, 5, false, true),
            new Design("bedrock_spruce_footbridge", "decorative-spru-0ykozsjo.mcstructure",
                    RoadPalette.SPRUCE_BRIDGE, Form.ROPE, 5, 10, 0, false, false),
            new Design("bedrock_stone_trestle", "stonel-bridge-ercejax1.mcstructure",
                    RoadPalette.STONE_BRIDGE, Form.TRESTLE, 6, 9, 3, false, true),
            new Design("watchtower_arcade", "reference:fortified-river", RoadPalette.STONE_BRIDGE,
                    Form.WATCHTOWER, 8, 16, 8, false, true),
            new Design("great_river_arch", "reference:unequal-spans", RoadPalette.STONE_BRIDGE,
                    Form.GRAND_SPAN, 10, 22, 12, false, false),
            new Design("triumphal_crossing", "reference:roman-gate", RoadPalette.STONE_BRIDGE,
                    Form.TRIUMPHAL, 9, 18, 9, false, true),
            new Design("cloister_arch", "reference:weathered-arcade", RoadPalette.MOSSY_BRIDGE,
                    Form.CLOISTER, 6, 12, 6, false, false),
            new Design("ravine_gallery", "reference:open-spandrel", RoadPalette.STONE_BRIDGE,
                    Form.GORGE, 5, 48, 22, false, true)
    );

    private BridgeDesignCatalog() {
    }

    static Design select(long bridgeAnchorKey, int spanBlocks) {
        long mixed = bridgeAnchorKey
                ^ ((long) spanBlocks * 0x9E3779B97F4A7C15L)
                ^ (bridgeAnchorKey >>> 29);
        mixed ^= mixed >>> 33;
        mixed *= 0xFF51AFD7ED558CCDL;
        mixed ^= mixed >>> 33;
        int bucket = Math.floorMod(mixed, 100);
        return DESIGNS.get(bucket < 80 ? bucket % 20 : 20 + bucket % 5);
    }

    static Design contextual(Design base, String biome, int depth, boolean civic) {
        Form form = base.form().masonry() ? base.form()
                : depth >= 10 ? (civic ? Form.VIADUCT : Form.ARCH)
                : civic && (base.ruined() || base.form() == Form.ROPE) ? Form.COVERED : base.form();
        return new Design(base.id(), base.sourceAsset(), RoadPalette.regionalStyle(biome, base.style()),
                form, base.bayLength(), base.pierSpacing(), base.archDepth(),
                civic && (base.roof() || form == Form.COVERED), civic || base.lanterns());
    }

    static List<Design> all() {
        return DESIGNS;
    }

    static int count() {
        return DESIGNS.size();
    }
}
