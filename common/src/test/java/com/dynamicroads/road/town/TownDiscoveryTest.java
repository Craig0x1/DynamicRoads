package com.dynamicroads.road.town;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadType;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TownDiscoveryTest {
    @Test
    void candidatesRemainInTheRequestedSpreadCellFarFromSpawn() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        var spread = new RandomSpreadStructurePlacement(34, 8, RandomSpreadType.LINEAR, 10387312);
        for (int grid : new int[]{-20, -1, 0, 19, 20}) {
            var candidate = TownDiscovery.candidateInCell(spread, 42L, grid, -grid);
            assertEquals(grid, Math.floorDiv(candidate.x(), spread.spacing()));
            assertEquals(-grid, Math.floorDiv(candidate.z(), spread.spacing()));
        }
    }
}
