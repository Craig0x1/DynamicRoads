package com.dynamicroads.entity;

import com.dynamicroads.DynamicRoads;
import dev.architectury.registry.level.entity.SpawnPlacementsRegistry;
import dev.architectury.registry.registries.DeferredRegister;
import dev.architectury.registry.registries.RegistrySupplier;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.SpawnPlacementTypes;
import net.minecraft.world.entity.monster.PatrollingMonster;
import net.minecraft.world.level.levelgen.Heightmap;

public final class DynamicRoadsEntities {
    public static final DeferredRegister<EntityType<?>> ENTITIES =
            DeferredRegister.create(DynamicRoads.MOD_ID, Registries.ENTITY_TYPE);
    private static final ResourceKey<EntityType<?>> BANDIT_KEY = ResourceKey.create(
            Registries.ENTITY_TYPE,
            Identifier.fromNamespaceAndPath(DynamicRoads.MOD_ID, "bandit")
    );
    public static final RegistrySupplier<EntityType<BanditEntity>> BANDIT = ENTITIES.register(
            "bandit",
            () -> EntityType.Builder.of(BanditEntity::new, MobCategory.MONSTER)
                    .sized(0.6F, 1.95F)
                    .clientTrackingRange(10)
                    .notInPeaceful()
                    .build(BANDIT_KEY)
    );
    private static boolean initialized;

    private DynamicRoadsEntities() {
    }

    public static synchronized void init() {
        if (initialized) {
            return;
        }
        initialized = true;
        ENTITIES.register();
        SpawnPlacementsRegistry.register(
                BANDIT,
                SpawnPlacementTypes.ON_GROUND,
                Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                (type, level, reason, pos, random) ->
                        PatrollingMonster.checkPatrollingMonsterSpawnRules(type, level, reason, pos, random)
        );
    }
}
