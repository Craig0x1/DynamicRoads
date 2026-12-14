package com.dynamicroads.road.graph;

/**
 * One-block road tangent used by the width brush and bridge modules.
 */
public record RoadDirection(int dx, int dz) {
    public RoadDirection {
        dx = Integer.signum(dx);
        dz = Integer.signum(dz);
        if (dx == 0 && dz == 0) {
            throw new IllegalArgumentException("Road direction cannot be zero");
        }
    }

    public RoadDirection perpendicular() {
        return new RoadDirection(-this.dz, this.dx);
    }
}
