package com.dynamicroads.neoforge;

import com.dynamicroads.DynamicRoadsLifecycle;
import com.dynamicroads.DynamicRoads;
import com.dynamicroads.client.DynamicRoadsClient;
import com.dynamicroads.entity.BanditEntity;
import com.dynamicroads.entity.DynamicRoadsEntities;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

@Mod(DynamicRoads.MOD_ID)
public final class DynamicRoadsNeoForge {
    public DynamicRoadsNeoForge(IEventBus modBus) {
        DynamicRoads.init();
        modBus.addListener(EventPriority.HIGHEST, EntityAttributeCreationEvent.class, event -> {
            event.put(DynamicRoadsEntities.BANDIT.get(), BanditEntity.createAttributes().build());
        });
        DynamicRoadsLifecycle.configure(FMLPaths.CONFIGDIR.get());
        if (FMLEnvironment.getDist() == Dist.CLIENT) {
            DynamicRoadsClient.init();
        }

        IEventBus gameBus = NeoForge.EVENT_BUS;
        gameBus.addListener(ServerStartedEvent.class, event ->
                DynamicRoadsLifecycle.serverStarted(event.getServer()));
        gameBus.addListener(ServerTickEvent.Post.class, event ->
                DynamicRoadsLifecycle.serverTick(event.getServer()));
        gameBus.addListener(ChunkEvent.Load.class, event -> {
            if (event.getChunk().getLevel() instanceof ServerLevel level) {
                DynamicRoadsLifecycle.chunkLoaded(level, event.getChunk(), event.isNewChunk());
            }
        });
        gameBus.addListener(ChunkEvent.Unload.class, event -> {
            if (event.getChunk().getLevel() instanceof ServerLevel level) {
                DynamicRoadsLifecycle.chunkUnloaded(level, event.getChunk());
            }
        });
        gameBus.addListener(ServerStoppingEvent.class, event ->
                DynamicRoadsLifecycle.serverStopping());
    }
}
