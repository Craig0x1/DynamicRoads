package com.dynamicroads.road.worldgen;

import com.dynamicroads.DynamicRoads;
import dev.architectury.registry.level.biome.BiomeModifications;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;

public final class RoadBiomeIntegration {
    private static final ResourceKey<PlacedFeature> ROAD = ResourceKey.create(
            Registries.PLACED_FEATURE,
            Identifier.fromNamespaceAndPath(DynamicRoads.MOD_ID, "road")
    );
    private static boolean initialized;

    private RoadBiomeIntegration() {
    }

    public static synchronized void init() {
        if (initialized) {
            return;
        }
        initialized = true;
        BiomeModifications.addProperties(
                context -> context.hasTag(BiomeTags.IS_OVERWORLD),
                (context, properties) -> properties.getGenerationProperties()
                        .addFeature(GenerationStep.Decoration.TOP_LAYER_MODIFICATION, ROAD)
        );
    }
}
