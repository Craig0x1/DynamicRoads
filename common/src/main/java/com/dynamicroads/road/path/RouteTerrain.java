package com.dynamicroads.road.path;

import com.dynamicroads.road.graph.RoadNode;

import java.util.concurrent.ConcurrentHashMap;

final class RouteTerrain implements TerrainSource {
    private final TerrainSource source;
    private final ConcurrentHashMap<Long, TerrainSample> samples = new ConcurrentHashMap<>();

    private RouteTerrain(TerrainSource source) {
        this.source = source;
    }

    static TerrainSource cached(TerrainSource source) {
        return source == null || source instanceof RouteTerrain ? source : new RouteTerrain(source);
    }

    @Override
    public TerrainSample sample(int x, int z) {
        return samples.computeIfAbsent(RoadNode.blockKey(x, z), ignored -> source.sample(x, z));
    }

    @Override
    public int minY() {
        return source.minY();
    }

    @Override
    public int maxY() {
        return source.maxY();
    }

    @Override
    public boolean isOcean(int x, int z) {
        return source.isOcean(x, z);
    }

    @Override
    public boolean isRiver(int x, int z) {
        return source.isRiver(x, z);
    }

    @Override
    public String biomeAt(int x, int y, int z) {
        return source.biomeAt(x, y, z);
    }
}
