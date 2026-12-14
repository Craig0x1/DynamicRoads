package com.dynamicroads.road;

import com.dynamicroads.DynamicRoads;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import net.minecraft.resources.Identifier;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Runtime-tunable road-generation settings loaded from {@code config/dynamicroads.json}.
 */
public final class RoadConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static volatile RoadConfig instance = defaults();
    public int configVersion;

    public boolean enabled = true;
    /** Ensure every discovered town receives road geometry in loaded chunks. */
    public boolean guaranteeTownConnections = true;
    /** Existing terrain may include player builds, even when its blocks look natural. */
    public boolean retrofitLoadedChunks = false;
    public int discoveryIntervalTicks = 200;
    public int discoveryRadiusChunks = 96;
    public int predictionRadiusChunks = 64;
    public int minimumTownDegree = 1;
    public int maximumTownConnectionBlocks = 800;
    public int macroStepBlocks = 6;
    public int maxPathExpansions = 300_000;
    public int terrainRouteMaximumDistanceBlocks = 2048;
    public int maxConcurrentPathJobs = 2;
    public int roadWidth = 4;
    public String roadStyle = "auto";
    public int bridgeRailSpacing = 4;
    public int smallRiverMaximumDepth = 3;
    public int bridgeMaximumDepth = 128;
    public int islandBridgeMinimumGapBlocks = 20;
    public int islandBridgeMaximumGapBlocks = 100;
    public int maximumOceanCrossingBlocks = 100;
    public int terrainBridgeMinimumDropBlocks = 3;
    public int terrainBridgeDescentScanBlocks = 12;
    public int maximumRoadGradeBlocks = 1;
    public int pathRetryTicks = 600;
    public double roadReuseCostMultiplier = 0.3D;
    public List<String> connectableStructureIds = new ArrayList<>();

    private RoadConfig() {
    }

    public static RoadConfig get() {
        return instance;
    }

    public static void load(Path configDirectory) {
        Path file = configDirectory.resolve("dynamicroads.json");
        RoadConfig loaded = defaults();

        try {
            Files.createDirectories(configDirectory);
            if (Files.exists(file)) {
                try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                    RoadConfig decoded = GSON.fromJson(reader, RoadConfig.class);
                    if (decoded != null) {
                        loaded = decoded;
                    }
                }
            }
            loaded.sanitize();
            Files.writeString(
                    file,
                    GSON.toJson(loaded) + System.lineSeparator(),
                    StandardCharsets.UTF_8
            );
        } catch (IOException | JsonParseException exception) {
            DynamicRoads.LOGGER.error("Unable to load road configuration; using defaults", exception);
            loaded = defaults();
        }

        instance = loaded;
    }

    public Set<Identifier> configuredStructureIds() {
        Set<Identifier> ids = new LinkedHashSet<>();
        for (String raw : this.connectableStructureIds) {
            if (raw == null) {
                DynamicRoads.LOGGER.warn("Ignoring null structure identifier");
                continue;
            }
            Identifier id = Identifier.tryParse(raw);
            if (id != null) {
                ids.add(id);
            } else {
                DynamicRoads.LOGGER.warn("Ignoring invalid structure identifier '{}'", raw);
            }
        }
        return Set.copyOf(ids);
    }

    private void sanitize() {
        if (this.configVersion < 2) {
            this.terrainRouteMaximumDistanceBlocks = 0;
            this.maxConcurrentPathJobs = 2;
            this.bridgeRailSpacing = 4;
            this.smallRiverMaximumDepth = 3;
        }
        if (this.configVersion < 3) {
            this.predictionRadiusChunks = 64;
            this.maximumTownConnectionBlocks = 800;
        }
        if (this.configVersion < 4) {
            this.roadWidth = 4;
        }
        if (this.configVersion < 5) {
            this.islandBridgeMinimumGapBlocks = 20;
            this.islandBridgeMaximumGapBlocks = 50;
        }
        if (this.configVersion < 6) {
            this.terrainRouteMaximumDistanceBlocks = 2048;
        }
        if (this.configVersion < 7) {
            this.maximumOceanCrossingBlocks = 100;
        }
        if (this.configVersion < 8) {
            this.islandBridgeMaximumGapBlocks = 100;
        }
        if (this.configVersion < 9) {
            this.minimumTownDegree = 1;
            this.terrainBridgeMinimumDropBlocks = 3;
            this.terrainBridgeDescentScanBlocks = 12;
            this.maximumRoadGradeBlocks = 1;
        }
        this.configVersion = 10;
        this.discoveryIntervalTicks = Math.max(20, this.discoveryIntervalTicks);
        this.discoveryRadiusChunks = clamp(this.discoveryRadiusChunks, 16, 512);
        this.predictionRadiusChunks = clamp(this.predictionRadiusChunks, 32, 256);
        this.minimumTownDegree = clamp(this.minimumTownDegree, 1, 3);
        this.maximumTownConnectionBlocks = clamp(this.maximumTownConnectionBlocks, 128, 4096);
        this.macroStepBlocks = clamp(this.macroStepBlocks, 4, 8);
        this.maxPathExpansions = clamp(this.maxPathExpansions, 10_000, 1_000_000);
        this.terrainRouteMaximumDistanceBlocks = clamp(
                this.terrainRouteMaximumDistanceBlocks,
                0,
                8192
        );
        this.maxConcurrentPathJobs = clamp(this.maxConcurrentPathJobs, 1, 4);
        this.roadWidth = clamp(this.roadWidth, 3, 5);
        this.bridgeRailSpacing = clamp(this.bridgeRailSpacing, 1, 16);
        this.smallRiverMaximumDepth = clamp(this.smallRiverMaximumDepth, 1, 8);
        this.bridgeMaximumDepth = clamp(this.bridgeMaximumDepth, 8, 192);
        this.islandBridgeMinimumGapBlocks = clamp(this.islandBridgeMinimumGapBlocks, 0, 128);
        this.islandBridgeMaximumGapBlocks = clamp(this.islandBridgeMaximumGapBlocks, 8, 256);
        if (this.islandBridgeMaximumGapBlocks < this.islandBridgeMinimumGapBlocks) {
            this.islandBridgeMaximumGapBlocks = this.islandBridgeMinimumGapBlocks;
        }
        this.maximumOceanCrossingBlocks = clamp(this.maximumOceanCrossingBlocks, 8, 100);
        this.terrainBridgeMinimumDropBlocks = clamp(
                this.terrainBridgeMinimumDropBlocks,
                2,
                16
        );
        this.terrainBridgeDescentScanBlocks = clamp(
                this.terrainBridgeDescentScanBlocks,
                4,
                32
        );
        this.maximumRoadGradeBlocks = clamp(this.maximumRoadGradeBlocks, 0, 3);
        this.pathRetryTicks = clamp(this.pathRetryTicks, 20, 12_000);
        this.roadReuseCostMultiplier = Double.isFinite(this.roadReuseCostMultiplier)
                ? Math.clamp(this.roadReuseCostMultiplier, 0.1D, 1.0D) : 0.3D;
        if (this.connectableStructureIds == null) {
            this.connectableStructureIds = new ArrayList<>();
        }
    }

    private static RoadConfig defaults() {
        RoadConfig config = new RoadConfig();
        config.configVersion = 10;
        return config;
    }

    private static int clamp(int value, int minimum, int maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }
}
