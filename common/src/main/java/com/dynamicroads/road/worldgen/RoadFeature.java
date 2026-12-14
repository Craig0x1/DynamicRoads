package com.dynamicroads.road.worldgen;

import com.dynamicroads.DynamicRoads;
import com.dynamicroads.road.graph.RoadPlacementSnapshot;
import com.dynamicroads.road.town.ProtectedBox;
import com.dynamicroads.road.town.TownDiscovery;
import com.mojang.serialization.MapCodec;
import dev.architectury.registry.registries.DeferredRegister;
import dev.architectury.registry.registries.RegistrySupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.structure.StructureStart;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Surface-stage feature that writes every cached road node belonging to the feature's chunk.
 * A single invocation per chunk is sufficient because the feature itself selects the entire
 * persisted corridor segment for that chunk.
 */
public record RoadFeature() implements Feature {
    public static final MapCodec<RoadFeature> MAP_CODEC = MapCodec.unit(new RoadFeature());
    private static final DeferredRegister<MapCodec<? extends Feature>> FEATURE_TYPES =
            DeferredRegister.create(DynamicRoads.MOD_ID, Registries.FEATURE_TYPE);
    private static final RegistrySupplier<MapCodec<? extends Feature>> ROAD_TYPE =
            FEATURE_TYPES.register("road", () -> MAP_CODEC);
    private static boolean registered;

    public static void register() {
        if (registered) {
            return;
        }
        registered = true;
        FEATURE_TYPES.register();
    }

    @Override
    public MapCodec<RoadFeature> codec() {
        return MAP_CODEC;
    }

    @Override
    public boolean place(
            WorldGenLevel level,
            ChunkGenerator chunkGenerator,
            RandomSource random,
            BlockPos origin
    ) {
        RoadPlacementSnapshot snapshot = RoadWorldgenCache.get(level.getLevel().dimension());
        if (snapshot.revision() < 0L) {
            return false;
        }
        long chunkKey = ChunkPos.pack(
                Math.floorDiv(origin.getX(), 16),
                Math.floorDiv(origin.getZ(), 16)
        );
        if (!snapshot.hasPlacementNodes(chunkKey)) {
            return false;
        }
        ChunkAccess chunk = level.getChunk(origin);
        List<ProtectedBox> currentStructureProtection = new ArrayList<>();
        for (StructureStart start : chunk.getAllStarts().values()) {
            if (TownDiscovery.isConnectableTown(level.getLevel(), start.getStructure())) {
                currentStructureProtection.addAll(TownDiscovery.protectedTownBoxes(start));
            } else {
                currentStructureProtection.addAll(TownDiscovery.allStructureBoxes(start));
            }
        }
        return RoadBlockPlacer.placeChunkTerrainAware(
                level, chunkKey, snapshot, currentStructureProtection
        ) > 0;
    }

    @Override
    public Stream<Holder<Feature>> getSubFeatures() {
        return Stream.empty();
    }
}
