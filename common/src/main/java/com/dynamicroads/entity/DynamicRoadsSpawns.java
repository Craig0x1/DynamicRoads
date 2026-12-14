package com.dynamicroads.entity;

import dev.architectury.registry.level.biome.BiomeModifications;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.util.valueproviders.UniformInt;

public final class DynamicRoadsSpawns {
    private static boolean initialized;

    private DynamicRoadsSpawns() {
    }

    public static synchronized void init() {
        if (initialized) {
            return;
        }
        initialized = true;
        BiomeModifications.addProperties(
                context -> context.hasTag(BiomeTags.IS_OVERWORLD),
                (context, properties) -> properties.getSpawnProperties().addSpawn(
                        MobCategory.MONSTER,
                        new MobSpawnSettings.SpawnerData(
                                DynamicRoadsEntities.BANDIT.get(),
                                UniformInt.of(1, 3)
                        ),
                        2
                )
        );
    }
}
