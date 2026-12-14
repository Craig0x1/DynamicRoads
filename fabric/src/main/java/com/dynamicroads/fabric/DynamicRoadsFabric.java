package com.dynamicroads.fabric;

import com.dynamicroads.DynamicRoadsLifecycle;
import com.dynamicroads.DynamicRoads;
import com.dynamicroads.entity.BanditEntity;
import com.dynamicroads.entity.DynamicRoadsEntities;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.fabricmc.loader.api.FabricLoader;

public final class DynamicRoadsFabric implements ModInitializer {
    @Override
    public void onInitialize() {
        DynamicRoads.init();
        FabricDefaultAttributeRegistry.register(
                DynamicRoadsEntities.BANDIT.get(),
                BanditEntity.createAttributes()
        );
        DynamicRoadsLifecycle.configure(FabricLoader.getInstance().getConfigDir());

        ServerLifecycleEvents.SERVER_STARTED.register(DynamicRoadsLifecycle::serverStarted);
        ServerTickEvents.END_SERVER_TICK.register(DynamicRoadsLifecycle::serverTick);
        ServerChunkEvents.CHUNK_LOAD.register((level, chunk, newChunk) ->
                DynamicRoadsLifecycle.chunkLoaded(level, chunk, newChunk));
        ServerChunkEvents.CHUNK_UNLOAD.register(DynamicRoadsLifecycle::chunkUnloaded);
        ServerLifecycleEvents.SERVER_STOPPING.register(server ->
                DynamicRoadsLifecycle.serverStopping());
    }
}
