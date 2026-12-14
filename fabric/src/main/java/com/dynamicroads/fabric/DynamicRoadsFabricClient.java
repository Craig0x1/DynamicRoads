package com.dynamicroads.fabric;

import com.dynamicroads.client.DynamicRoadsClient;
import net.fabricmc.api.ClientModInitializer;

public final class DynamicRoadsFabricClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        DynamicRoadsClient.init();
    }
}
