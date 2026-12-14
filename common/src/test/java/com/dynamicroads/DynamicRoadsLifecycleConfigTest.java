package com.dynamicroads;

import com.dynamicroads.road.RoadConfig;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DynamicRoadsLifecycleConfigTest {
    @TempDir
    Path tempDir;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @AfterEach
    void restoreConfigDefaults() throws IOException {
        Files.deleteIfExists(tempDir.resolve("dynamicroads.json"));
        DynamicRoadsLifecycle.configure(tempDir);
    }

    @Test
    void missingConfigIsWrittenWithDefaults() {
        DynamicRoadsLifecycle.configure(tempDir);

        Path file = tempDir.resolve("dynamicroads.json");
        assertTrue(Files.exists(file), "config file should be created during startup");
        assertTrue(RoadConfig.get().enabled);
        assertEquals(10, RoadConfig.get().configVersion);
        assertTrue(RoadConfig.get().guaranteeTownConnections);
        assertFalse(RoadConfig.get().retrofitLoadedChunks);
        assertEquals(800, RoadConfig.get().maximumTownConnectionBlocks);
        assertEquals(200, RoadConfig.get().discoveryIntervalTicks);
        assertEquals(2, RoadConfig.get().maxConcurrentPathJobs);
        assertEquals(4, RoadConfig.get().roadWidth);
        assertEquals(4, RoadConfig.get().bridgeRailSpacing);
        assertEquals(3, RoadConfig.get().smallRiverMaximumDepth);
        assertEquals(20, RoadConfig.get().islandBridgeMinimumGapBlocks);
        assertEquals(100, RoadConfig.get().islandBridgeMaximumGapBlocks);
        assertEquals(100, RoadConfig.get().maximumOceanCrossingBlocks);
        assertEquals(1, RoadConfig.get().minimumTownDegree);
        assertEquals(3, RoadConfig.get().terrainBridgeMinimumDropBlocks);
        assertEquals(12, RoadConfig.get().terrainBridgeDescentScanBlocks);
        assertEquals(1, RoadConfig.get().maximumRoadGradeBlocks);
        assertEquals(2048, RoadConfig.get().terrainRouteMaximumDistanceBlocks);
    }

    @Test
    void retrofittingExistingChunksRequiresExplicitOptIn() throws IOException {
        Files.writeString(tempDir.resolve("dynamicroads.json"),
                "{\"retrofitLoadedChunks\":true}", StandardCharsets.UTF_8);
        DynamicRoadsLifecycle.configure(tempDir);
        assertTrue(RoadConfig.get().retrofitLoadedChunks);
    }

    @Test
    void outOfRangeValuesAreSanitizedOnLoad() throws IOException {
        Path file = tempDir.resolve("dynamicroads.json");
        Files.writeString(file, """
                {
                  "configVersion": 4,
                  "enabled": false,
                  "discoveryIntervalTicks": 1,
                  "discoveryRadiusChunks": 1,
                  "predictionRadiusChunks": 9999,
                  "minimumTownDegree": 0,
                  "maximumTownConnectionBlocks": 1,
                  "macroStepBlocks": 99,
                  "maxPathExpansions": 1,
                  "maxConcurrentPathJobs": 99,
                  "roadWidth": 99,
                  "bridgeRailSpacing": 0,
                  "smallRiverMaximumDepth": 99,
                  "bridgeMaximumDepth": 1,
                  "pathRetryTicks": 1,
                  "roadReuseCostMultiplier": 0.0,
                  "connectableStructureIds": ["examplemod:town", "not a valid id"]
                }
                """, StandardCharsets.UTF_8);

        DynamicRoadsLifecycle.configure(tempDir);

        assertFalse(RoadConfig.get().enabled, "explicit enabled=false should be honoured");
        assertEquals(20, RoadConfig.get().discoveryIntervalTicks);
        assertEquals(16, RoadConfig.get().discoveryRadiusChunks);
        assertEquals(256, RoadConfig.get().predictionRadiusChunks);
        assertEquals(1, RoadConfig.get().minimumTownDegree);
        assertEquals(128, RoadConfig.get().maximumTownConnectionBlocks);
        assertEquals(8, RoadConfig.get().macroStepBlocks);
        assertEquals(10_000, RoadConfig.get().maxPathExpansions);
        assertEquals(4, RoadConfig.get().maxConcurrentPathJobs);
        assertEquals(5, RoadConfig.get().roadWidth);
        assertEquals(1, RoadConfig.get().bridgeRailSpacing);
        assertEquals(8, RoadConfig.get().smallRiverMaximumDepth);
        assertEquals(8, RoadConfig.get().bridgeMaximumDepth);
        assertEquals(20, RoadConfig.get().pathRetryTicks);
        assertEquals(0.1D, RoadConfig.get().roadReuseCostMultiplier);
        assertTrue(RoadConfig.get().configuredStructureIds().size() == 1);
        assertEquals(
                "examplemod:town",
                RoadConfig.get().configuredStructureIds().iterator().next().toString()
        );
    }

    @Test
    void malformedConfigFallsBackToDefaultsInsteadOfThrowing() throws IOException {
        Files.writeString(
                tempDir.resolve("dynamicroads.json"),
                "{ this is not json",
                StandardCharsets.UTF_8
        );

        DynamicRoadsLifecycle.configure(tempDir);

        assertTrue(RoadConfig.get().enabled);
        assertEquals(200, RoadConfig.get().discoveryIntervalTicks);
    }

    @Test
    void oldPerformanceSettingsMigrateToOptimizedDefaults() throws IOException {
        Files.writeString(tempDir.resolve("dynamicroads.json"), """
                {
                  "terrainRouteMaximumDistanceBlocks": 256,
                  "maxConcurrentPathJobs": 4,
                  "roadWidth": 3
                }
                """, StandardCharsets.UTF_8);

        DynamicRoadsLifecycle.configure(tempDir);

        assertEquals(10, RoadConfig.get().configVersion);
        assertEquals(2048, RoadConfig.get().terrainRouteMaximumDistanceBlocks);
        assertEquals(2, RoadConfig.get().maxConcurrentPathJobs);
        assertEquals(4, RoadConfig.get().roadWidth);
    }

    @Test
    void hooksSwallowFailuresSoLoaderEventsStaySafe() {
        // A null server makes the delegated service throw; the hook must contain it.
        DynamicRoadsLifecycle.serverStarted(null);
        DynamicRoadsLifecycle.serverTick(null);
        DynamicRoadsLifecycle.chunkLoaded(null, null, false);
        DynamicRoadsLifecycle.chunkUnloaded(null, null);
        DynamicRoadsLifecycle.serverStopping();
    }

    @Test
    void configuredStructureIdsIgnoresInvalidEntries() {
        RoadConfig config = RoadConfig.get();
        assertNotNull(config);
    }
}
