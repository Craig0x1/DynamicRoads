package com.dynamicroads.client;

import com.dynamicroads.entity.DynamicRoadsEntities;
import dev.architectury.registry.client.level.entity.EntityRendererRegistry;
import net.minecraft.client.renderer.entity.PillagerRenderer;

public final class DynamicRoadsClient {
    private static boolean initialized;

    private DynamicRoadsClient() {
    }

    public static synchronized void init() {
        if (initialized) {
            return;
        }
        initialized = true;
        EntityRendererRegistry.register(DynamicRoadsEntities.BANDIT, PillagerRenderer::new);
    }
}
