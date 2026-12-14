package com.dynamicroads.road;

import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoadNetworkServiceTest {
    @Test
    void joiningAndTeleportingTriggerPredictionButSmallMovementsDoNot() {
        var origin = new ChunkPos(-64, -20);
        var distant = new ChunkPos(648, 48);
        assertTrue(RoadNetworkService.needsPrediction(null, origin, 64));
        assertFalse(RoadNetworkService.needsPrediction(origin, new ChunkPos(-63, -21), 64));
        assertTrue(RoadNetworkService.needsPrediction(origin, distant, 64));
        assertTrue(RoadNetworkService.needsPrediction(new ChunkPos(625, 62), distant, 64));
        assertTrue(RoadNetworkService.needsPrediction(distant, origin, 64));
    }
}
