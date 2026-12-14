package com.dynamicroads.mixin;

import com.dynamicroads.DynamicRoadsLifecycle;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Feeds generated/loaded structure starts to road discovery. Minecraft exposes no loader event for
 * this callback, so a mixin is the only hook point; the injected body is failure-isolated.
 */
@Mixin(value = ServerLevel.class, remap = false)
abstract class ServerLevelStructureStartMixin {
    @Inject(method = "onStructureStartsAvailable", at = @At("RETURN"))
    private void dynamicRoads$discoverTownStarts(ChunkAccess chunk, CallbackInfo callback) {
        DynamicRoadsLifecycle.structureStarts((ServerLevel) (Object) this, chunk);
    }
}
