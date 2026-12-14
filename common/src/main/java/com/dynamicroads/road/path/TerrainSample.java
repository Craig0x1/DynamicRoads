package com.dynamicroads.road.path;

public record TerrainSample(int surfaceY, int oceanFloorY) {
    public int waterDepth() {
        return Math.max(0, this.surfaceY - this.oceanFloorY);
    }

    public boolean isWater() {
        return this.waterDepth() > 1;
    }
}
