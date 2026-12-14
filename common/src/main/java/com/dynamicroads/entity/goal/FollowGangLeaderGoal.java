package com.dynamicroads.entity.goal;

import com.dynamicroads.entity.BanditEntity;
import net.minecraft.world.entity.ai.goal.Goal;

import java.util.EnumSet;

public final class FollowGangLeaderGoal extends Goal {
    private final BanditEntity follower;

    public FollowGangLeaderGoal(BanditEntity follower) {
        this.follower = follower;
        setFlags(EnumSet.of(Flag.MOVE));
    }

    @Override
    public boolean canUse() {
        if (follower.isLeader() || follower.getTarget() != null) {
            return false;
        }
        BanditEntity leader = follower.loadedLeader();
        return leader != null && leader.isAlive() && follower.distanceToSqr(leader) > 36.0D;
    }

    @Override
    public boolean canContinueToUse() {
        BanditEntity leader = follower.loadedLeader();
        return follower.isAlive() && follower.getTarget() == null
                && leader != null && leader.isAlive() && follower.distanceToSqr(leader) > 9.0D;
    }

    @Override
    public void start() {
        moveToLeader();
    }

    @Override
    public void tick() {
        if (follower.getNavigation().isDone()) {
            moveToLeader();
        }
    }

    @Override
    public void stop() {
        follower.getNavigation().stop();
    }

    private void moveToLeader() {
        BanditEntity leader = follower.loadedLeader();
        if (leader != null) {
            follower.getNavigation().moveTo(leader, 1.15D);
        }
    }
}
