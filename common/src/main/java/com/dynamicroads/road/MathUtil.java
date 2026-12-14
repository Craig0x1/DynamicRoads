package com.dynamicroads.road;

import net.minecraft.core.BlockPos;

public final class MathUtil {
    private MathUtil() {
    }

    public static int horizontalDistance(BlockPos first, BlockPos second) {
        int dx = first.getX() - second.getX();
        int dz = first.getZ() - second.getZ();
        return (int) Math.round(Math.sqrt((double) dx * dx + (double) dz * dz));
    }

    public static int floorDiv(int value, int divisor) {
        return Math.floorDiv(value, divisor);
    }
}
