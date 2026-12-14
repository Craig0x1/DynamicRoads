package com.dynamicroads.entity.goal;

import com.dynamicroads.entity.BanditEntity;
import com.dynamicroads.travel.RoadTravelService;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.goal.Goal;

import java.util.EnumSet;
import java.util.List;

public final class AmbushRoadGoal extends Goal {
    private final BanditEntity bandit;
    private BlockPos hidingSpot;
    private long waitingUntil;

    public AmbushRoadGoal(BanditEntity bandit) {
        this.bandit = bandit;
        setFlags(EnumSet.of(Flag.MOVE));
    }

    @Override
    public boolean canUse() {
        if (!bandit.isLeader() || bandit.mode() != BanditEntity.Mode.AMBUSH
                || bandit.getTarget() != null) {
            return false;
        }
        List<BlockPos> route = RoadTravelService.findRoute(
                (ServerLevel) bandit.level(),
                bandit.blockPosition(),
                0,
                48
        );
        if (route.isEmpty()) {
            bandit.roadQueryCooldown(bandit.level().getGameTime());
            return false;
        }
        hidingSpot = route.get(Math.min(4, route.size() - 1));
        waitingUntil = bandit.level().getGameTime() + 1200L;
        return true;
    }

    @Override
    public boolean canContinueToUse() {
        return bandit.isAlive() && bandit.getTarget() == null
                && hidingSpot != null && bandit.level().getGameTime() < waitingUntil;
    }

    @Override
    public void start() {
        bandit.getNavigation().moveTo(
                hidingSpot.getX() + 0.5D,
                hidingSpot.getY(),
                hidingSpot.getZ() + 0.5D,
                1.0D
        );
    }

    @Override
    public void tick() {
        if (bandit.getNavigation().isDone()
                && bandit.distanceToSqr(hidingSpot.getX() + 0.5D,
                hidingSpot.getY(), hidingSpot.getZ() + 0.5D) > 4.0D) {
            bandit.getNavigation().moveTo(
                    hidingSpot.getX() + 0.5D,
                    hidingSpot.getY(),
                    hidingSpot.getZ() + 0.5D,
                    1.0D
            );
        }
    }

    @Override
    public void stop() {
        bandit.getNavigation().stop();
        hidingSpot = null;
        bandit.roadQueryCooldown(bandit.level().getGameTime());
    }
}
