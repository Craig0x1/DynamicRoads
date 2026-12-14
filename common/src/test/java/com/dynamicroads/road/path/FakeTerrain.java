package com.dynamicroads.road.path;

import java.util.function.IntBinaryOperator;

/**
 * Deterministic {@link TerrainSource} for tests: heights come from a pure function so each case
 * stays readable without a real noise generator or chunk pipeline.
 */
final class FakeTerrain implements TerrainSource {
    private final IntBinaryOperator surface;
    private final IntBinaryOperator floor;
    private final int minY;
    private final int maxY;
    private int samples;

    private FakeTerrain(IntBinaryOperator surface, IntBinaryOperator floor, int minY, int maxY) {
        this.surface = surface;
        this.floor = floor;
        this.minY = minY;
        this.maxY = maxY;
    }

    /** Flat land at {@code surfaceY}. */
    static FakeTerrain flat(int surfaceY) {
        return new FakeTerrain((x, z) -> surfaceY, (x, z) -> surfaceY, -64, 320);
    }

    static FakeTerrain of(IntBinaryOperator surface, IntBinaryOperator floor) {
        return new FakeTerrain(surface, floor, -64, 320);
    }

    static FakeTerrain of(IntBinaryOperator surface, IntBinaryOperator floor, int minY, int maxY) {
        return new FakeTerrain(surface, floor, minY, maxY);
    }

    @Override
    public TerrainSample sample(int x, int z) {
        this.samples++;
        return new TerrainSample(this.surface.applyAsInt(x, z), this.floor.applyAsInt(x, z));
    }

    @Override
    public int minY() {
        return this.minY;
    }

    @Override
    public int maxY() {
        return this.maxY;
    }

    int sampleCount() {
        return this.samples;
    }
}
