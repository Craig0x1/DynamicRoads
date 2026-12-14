package com.dynamicroads;

import com.dynamicroads.command.DynamicRoadsCommand;
import com.dynamicroads.entity.DynamicRoadsEntities;
import com.dynamicroads.entity.DynamicRoadsSpawns;
import com.dynamicroads.road.worldgen.RoadFeature;
import com.dynamicroads.road.worldgen.RoadBiomeIntegration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Shared bootstrap for DynamicRoads.
 *
 * <p>Each loader entrypoint delegates here so registration, world-generation, saved data, and
 * gameplay setup remain in the common source set.</p>
 */
public final class DynamicRoads {
    public static final String MOD_ID = "dynamicroads";
    public static final String NETWORK_NAMESPACE = "dynamicroads";
    public static final Logger LOGGER = LoggerFactory.getLogger("DynamicRoads");

    private DynamicRoads() {
    }

    public static void init() {
        DynamicRoadsEntities.init();
        DynamicRoadsSpawns.init();
        RoadFeature.register();
        RoadBiomeIntegration.init();
        DynamicRoadsCommand.init();
    }

    public static String id(String path) {
        return MOD_ID + ":" + path;
    }
}
