package com.dynamicroads.road.path;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.core.Holder;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.biome.Biome;

import java.lang.reflect.Method;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Optional;

/**
 * Snapshot of the noise-only terrain APIs. It is safe for worker threads to sample base heights
 * without loading chunks or touching a live WorldGenRegion.
 */
public record TerrainSampler(
        ChunkGenerator generator,
        RandomState randomState,
        LevelHeightAccessor heightAccessor,
        long seed,
        Object biomes,
        MethodHandle biomeGetter
) implements TerrainSource {
    public static TerrainSampler capture(ServerLevel level) {
        ChunkGenerator generator = level.getChunkSource().getGenerator();
        RandomState randomState = level.getChunkSource().randomState();
        Object biomes =
                generator.getBiomeSource().createCachingResolver(randomState);
        return new TerrainSampler(
                generator,
                randomState,
                level,
                level.getSeed(),
                biomes,
                resolveBiomeGetter(biomes)
        );
    }

    @Override
    public TerrainSample sample(int x, int z) {
        return TerrainHeights.sample(this, x, z);
    }

    @Override
    public String biomeAt(int x, int y, int z) {
        return noiseBiome(x, y, z).flatMap(Holder::unwrapKey).map(key -> key.identifier().getPath()).orElse("");
    }

    @SuppressWarnings("unchecked")
    public Optional<Holder<Biome>> noiseBiome(int x, int y, int z) {
        try {
            Holder<Biome> biome = (Holder<Biome>) this.biomeGetter.invoke(
                    this.biomes, Math.floorDiv(x, 4), Math.floorDiv(y, 4), Math.floorDiv(z, 4));
            return Optional.ofNullable(biome);
        } catch (Throwable failure) {
            return Optional.empty();
        }
    }

    @Override
    public int minY() {
        return this.heightAccessor.getMinY();
    }

    @Override
    public int maxY() {
        return this.heightAccessor.getMaxY();
    }

    @Override
    @SuppressWarnings("unchecked")
    public boolean isOcean(int x, int z) {
        return this.hasBiomeTag(x, z, BiomeTags.IS_OCEAN);
    }

    @Override
    public boolean isRiver(int x, int z) {
        return this.hasBiomeTag(x, z, BiomeTags.IS_RIVER);
    }

    @SuppressWarnings("unchecked")
    private boolean hasBiomeTag(
            int x,
            int z,
            net.minecraft.tags.TagKey<Biome> tag
    ) {
        try {
            Holder<Biome> biome = (Holder<Biome>) this.biomeGetter.invoke(
                    this.biomes,
                    Math.floorDiv(x, 4),
                    Math.floorDiv(this.generator.getSeaLevel(), 4),
                    Math.floorDiv(z, 4)
            );
            return biome.is(tag);
        } catch (Throwable failure) {
            return false;
        }
    }

    private static MethodHandle resolveBiomeGetter(Object resolver) {
        MethodType invocationType = MethodType.methodType(
                Holder.class,
                Object.class,
                int.class,
                int.class,
                int.class
        );
        for (Class<?> type : resolver.getClass().getInterfaces()) {
            try {
                Method method = type.getMethod(
                        "getBiome",
                        int.class,
                        int.class,
                        int.class
                );
                return MethodHandles.publicLookup().unreflect(method).asType(invocationType);
            } catch (ReflectiveOperationException ignored) {
                try {
                    Method method = type.getMethod(
                            "getNoiseBiome",
                            int.class,
                            int.class,
                            int.class
                    );
                    return MethodHandles.publicLookup().unreflect(method).asType(invocationType);
                } catch (ReflectiveOperationException secondFailure) {
                    // Try the next public interface.
                }
            }
        }
        throw new IllegalStateException("No public biome resolver interface available");
    }
}
