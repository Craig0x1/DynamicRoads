package com.dynamicroads.entity.goal;

import com.dynamicroads.entity.BanditEntity;
import com.dynamicroads.travel.RoadTravelService;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.ai.goal.Goal;

import java.util.EnumSet;
import java.util.List;

public final class FollowRoadGoal extends Goal {
    private final BanditEntity bandit;
    private int stuckTicks;

    public FollowRoadGoal(BanditEntity bandit) {
        this.bandit = bandit;
        setFlags(EnumSet.of(Flag.MOVE));
    }

    @Override
    public boolean canUse() {
        if (!bandit.shouldFollowRoad(bandit.level().getGameTime()) || bandit.mode() == BanditEntity.Mode.AMBUSH) {
            return false;
        }
        List<BlockPos> route = RoadTravelService.findRoute(
                (net.minecraft.server.level.ServerLevel) bandit.level(),
                bandit.blockPosition(),
                0,
                64
        );
        if (route.isEmpty()) {
            bandit.roadQueryCooldown(bandit.level().getGameTime());
            return false;
        }
        bandit.setRoadRoute(route);
        return true;
    }

    @Override
    public boolean canContinueToUse() {
        return bandit.isAlive() && bandit.getTarget() == null
                && !bandit.roadRoute().isEmpty();
    }

    @Override
    public void start() {
        stuckTicks = 0;
        moveToCurrentWaypoint();
    }

    @Override
    public void tick() {
        if (bandit.getVehicle() != null && !(bandit.getVehicle() instanceof net.minecraft.world.entity.animal.equine.Horse)) {
            bandit.clearRoadRoute();
            return;
        }
        if (bandit.getNavigation().isDone()) {
            if (++stuckTicks > 40) {
                bandit.roadQueryCooldown(bandit.level().getGameTime());
                bandit.clearRoadRoute();
                return;
            }
            moveToCurrentWaypoint();
        }
    }

    @Override
    public void stop() {
        bandit.getNavigation().stop();
        stuckTicks = 0;
    }

    private void moveToCurrentWaypoint() {
        List<BlockPos> route = bandit.roadRoute();
        if (route.isEmpty()) {
            return;
        }
        BlockPos target = route.get(Math.min(bandit.roadWaypoint(), route.size() - 1));
        if (bandit.distanceToSqr(target.getX() + 0.5D, target.getY(), target.getZ() + 0.5D) <= 4.0D) {
            if (!bandit.advanceRoadWaypoint()) {
                return;
            }
            target = route.get(bandit.roadWaypoint());
        }
        if (!bandit.getNavigation().moveTo(target.getX() + 0.5D, target.getY(), target.getZ() + 0.5D,
                bandit.getVehicle() == null ? 1.0D : 1.15D)) {
            stuckTicks++;
        } else {
            stuckTicks = 0;
        }
    }
}
