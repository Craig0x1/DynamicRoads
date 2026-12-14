package com.dynamicroads.entity;

import com.dynamicroads.entity.goal.AmbushRoadGoal;
import com.dynamicroads.entity.goal.FollowGangLeaderGoal;
import com.dynamicroads.entity.goal.FollowRoadGoal;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.DifficultyInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.SpawnGroupData;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.animal.equine.Horse;
import net.minecraft.world.entity.monster.illager.Pillager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

import java.util.List;
import java.util.UUID;

public class BanditEntity extends Pillager {
    public enum Mode {
        ROAD,
        AMBUSH,
        MOUNTED
    }

    private UUID gangId = UUID.randomUUID();
    private UUID leaderId;
    private boolean leader = true;
    private Mode mode = Mode.ROAD;
    private long createdAt;
    private List<BlockPos> roadRoute = List.of();
    private int roadWaypoint;
    private long nextRoadQuery;
    private long nextLeaderQuery;
    private UUID cachedLeader;

    public BanditEntity(EntityType<? extends BanditEntity> type, Level level) {
        super(type, level);
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Pillager.createAttributes()
                .add(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH, 28.0D)
                .add(net.minecraft.world.entity.ai.attributes.Attributes.ARMOR, 3.0D);
    }

    @Override
    protected void registerGoals() {
        super.registerGoals();
        goalSelector.addGoal(4, new AmbushRoadGoal(this));
        goalSelector.addGoal(4, new FollowGangLeaderGoal(this));
        goalSelector.addGoal(4, new FollowRoadGoal(this));
    }

    @Override
    public SpawnGroupData finalizeSpawn(
            ServerLevelAccessor level,
            DifficultyInstance difficulty,
            EntitySpawnReason reason,
            SpawnGroupData spawnData
    ) {
        SpawnGroupData result = super.finalizeSpawn(level, difficulty, reason, spawnData);
        setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.CROSSBOW));
        createdAt = level.getLevel().getGameTime();
        return result;
    }

    @Override
    public void tick() {
        super.tick();
        if (!(level() instanceof ServerLevel serverLevel)) {
            return;
        }
        if (createdAt <= 0L) {
            createdAt = serverLevel.getGameTime();
        }
        Entity vehicle = getVehicle();
        if (vehicle instanceof Horse horse) {
            if (!horse.isAlive() || horse.getFluidHeight(FluidTags.WATER) > 1.0D) {
                stopRiding();
            }
        }
        if (serverLevel.getGameTime() - createdAt > 24_000L
                && serverLevel.getNearestPlayer(this, 64.0D) == null
                && getTarget() == null) {
            discard();
        }
    }

    @Override
    public boolean canControlVehicle() {
        return getVehicle() instanceof Horse || super.canControlVehicle();
    }

    @Override
    public boolean removeWhenFarAway(double distanceToClosestPlayer) {
        return false;
    }

    @Override
    public void checkDespawn() {
        // DynamicRoads gangs are bounded explicitly by RoadEncounters.
    }

    @Override
    protected void addAdditionalSaveData(ValueOutput output) {
        super.addAdditionalSaveData(output);
        output.store("Gang", UUIDUtil.CODEC, gangId);
        output.storeNullable("Leader", UUIDUtil.CODEC, leaderId);
        output.putBoolean("IsLeader", leader);
        output.putString("Mode", mode.name());
        output.putLong("CreatedAt", createdAt);
    }

    @Override
    protected void readAdditionalSaveData(ValueInput input) {
        super.readAdditionalSaveData(input);
        gangId = input.read("Gang", UUIDUtil.CODEC).orElseGet(UUID::randomUUID);
        leaderId = input.read("Leader", UUIDUtil.CODEC).orElse(null);
        leader = input.getBooleanOr("IsLeader", leaderId == null);
        mode = input.getString("Mode")
                .map(value -> {
                    try {
                        return Mode.valueOf(value);
                    } catch (IllegalArgumentException ignored) {
                        return Mode.ROAD;
                    }
                })
                .orElse(Mode.ROAD);
        createdAt = input.getLongOr("CreatedAt", 0L);
    }

    public UUID gangId() {
        return gangId;
    }

    public UUID leaderId() {
        return leaderId;
    }

    public boolean isLeader() {
        return leader;
    }

    public Mode mode() {
        return mode;
    }

    public void configureGang(UUID gang, boolean isLeader, UUID gangLeader, Mode gangMode) {
        gangId = gang;
        leader = isLeader;
        leaderId = isLeader ? null : gangLeader;
        mode = gangMode;
        setPersistenceRequired();
    }

    public BanditEntity loadedLeader() {
        if (leader || leaderId == null) {
            return null;
        }
        long now = level().getGameTime();
        if (cachedLeader != leaderId || now >= nextLeaderQuery) {
            Entity entity = level().getEntity(leaderId);
            cachedLeader = entity instanceof BanditEntity && ((BanditEntity) entity).isAlive()
                    ? entity.getUUID() : null;
            nextLeaderQuery = now + 20L;
        }
        Entity entity = cachedLeader == null ? null : level().getEntity(cachedLeader);
        return entity instanceof BanditEntity bandit ? bandit : null;
    }

    public void assignLeader(UUID newLeader) {
        leaderId = newLeader;
        leader = false;
        cachedLeader = null;
    }

    public boolean shouldFollowRoad(long now) {
        return leader && getTarget() == null && !isPassenger() && now >= nextRoadQuery;
    }

    public void roadQueryCooldown(long now) {
        nextRoadQuery = now + 100L;
    }

    public List<BlockPos> roadRoute() {
        return roadRoute;
    }

    public int roadWaypoint() {
        return roadWaypoint;
    }

    public void setRoadRoute(List<BlockPos> route) {
        roadRoute = List.copyOf(route);
        roadWaypoint = 0;
    }

    public boolean advanceRoadWaypoint() {
        roadWaypoint++;
        if (roadWaypoint >= roadRoute.size()) {
            roadRoute = List.of();
            roadWaypoint = 0;
            nextRoadQuery = level().getGameTime() + 40L;
            return false;
        }
        return true;
    }

    public void clearRoadRoute() {
        roadRoute = List.of();
        roadWaypoint = 0;
    }

    public void mount(Horse horse) {
        horse.setTamed(true);
        horse.setPersistenceRequired();
        startRiding(horse);
        mode = Mode.MOUNTED;
    }

    @Override
    protected SoundEvent getAmbientSound() {
        return SoundEvents.PILLAGER_AMBIENT;
    }
}
