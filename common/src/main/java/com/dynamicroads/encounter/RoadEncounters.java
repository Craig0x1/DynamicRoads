package com.dynamicroads.encounter;

import com.dynamicroads.entity.BanditEntity;
import com.dynamicroads.entity.DynamicRoadsEntities;
import com.dynamicroads.travel.RoadTravelService;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.entity.animal.equine.Horse;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.entity.npc.wanderingtrader.WanderingTrader;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.pathfinder.Path;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Bounded server-side encounter director for road travelers and outlaw gangs.
 */
public final class RoadEncounters {
    public static final String TAG = "dynamicroads.traveler";
    private static final String BIRTH = "dynamicroads.birth.";
    private static final int SCAN_INTERVAL = 100;
    private static final int UPDATE_INTERVAL = 20;
    private static final int PLAYER_COOLDOWN = 12_000;
    private static final int ENCOUNTER_LIFETIME = 24_000;
    private static final int MAX_LOADED = 16;
    private static final int MAX_SERVER_LOADED = 32;
    private static final int MAX_NEARBY = 6;
    private static final Map<net.minecraft.resources.ResourceKey<Level>, State> STATES = new HashMap<>();

    private RoadEncounters() {
    }

    public static void tick(ServerLevel level) {
        State state = STATES.computeIfAbsent(level.dimension(), ignored -> new State());
        long now = level.getGameTime();
        if (now >= state.nextUpdate) {
            state.nextUpdate = now + UPDATE_INTERVAL;
            state.playerCooldowns.entrySet().removeIf(entry -> entry.getValue() <= now);
            recoverLoadedTravelers(level, state);
            updateJourneys(level, state, now);
            cleanup(level, state, now);
        }
        if (now < state.nextScan || !level.getGameRules().get(net.minecraft.world.level.gamerules.GameRules.SPAWN_MOBS)) {
            return;
        }
        state.nextScan = now + SCAN_INTERVAL;
        if (state.journeys.size() >= MAX_LOADED || serverEncounterCount(level) >= MAX_SERVER_LOADED) {
            return;
        }
        ServerPlayer player = choosePlayer(level, state);
        if (player == null || state.playerCooldowns.getOrDefault(player.getUUID(), 0L) > now) {
            return;
        }
        List<BlockPos> route = RoadTravelService.findRoute(level, player.blockPosition(), 24, 48);
        if (route.isEmpty() || !safeSpawn(level, route.getFirst())) {
            state.playerCooldowns.put(player.getUUID(), now + 200L);
            return;
        }

        boolean hostile = level.getDifficulty() != Difficulty.PEACEFUL && level.isSpawningMonsters();
        int roll = level.getRandom().nextInt(hostile ? 4 : 2);
        if (hostile && roll < 2) {
            if (spawnGang(level, route, now)) {
                state.playerCooldowns.put(player.getUUID(), now + PLAYER_COOLDOWN);
            }
            return;
        }
        Mob traveler = spawnTraveler(level, hostile && roll == 2 ? EntityTypes.WANDERING_TRADER : EntityTypes.VILLAGER,
                route.getFirst(), now);
        if (traveler != null) {
            state.journeys.put(traveler.getUUID(), new Journey(traveler.getUUID(), route, now));
            state.playerCooldowns.put(player.getUUID(), now + PLAYER_COOLDOWN);
            addBirthTag(traveler, now);
        }
    }

    public static void clear() {
        STATES.clear();
    }

    private static ServerPlayer choosePlayer(ServerLevel level, State state) {
        List<ServerPlayer> players = level.players();
        if (players.isEmpty()) {
            return null;
        }
        int index = Math.floorMod(state.playerCursor++, players.size());
        return players.get(index);
    }

    private static boolean spawnGang(ServerLevel level, List<BlockPos> route, long now) {
        if (nearbyEncounterCount(level, route.getFirst()) >= MAX_NEARBY) {
            return false;
        }
        BanditEntity leader = DynamicRoadsEntities.BANDIT.get().create(level, EntitySpawnReason.EVENT);
        if (leader == null || !place(level, leader, route.getFirst())) {
            return false;
        }
        UUID gangId = UUID.randomUUID();
        BanditEntity.Mode mode = switch (level.getRandom().nextInt(3)) {
            case 0 -> BanditEntity.Mode.ROAD;
            case 1 -> BanditEntity.Mode.MOUNTED;
            default -> BanditEntity.Mode.AMBUSH;
        };
        leader.configureGang(gangId, true, null, mode);
        leader.addTag(TAG);
        leader.setRoadRoute(route);
        leader.finalizeSpawn(level, level.getCurrentDifficultyAt(route.getFirst()), EntitySpawnReason.EVENT, null);
        if (!level.addFreshEntity(leader)) {
            return false;
        }
        addBirthTag(leader, now);

        if (mode == BanditEntity.Mode.MOUNTED) {
            Horse horse = EntityTypes.HORSE.create(level, EntitySpawnReason.EVENT);
            BlockPos mountPos = route.get(Math.min(1, route.size() - 1));
            if (horse != null && place(level, horse, mountPos)) {
                horse.finalizeSpawn(level, level.getCurrentDifficultyAt(mountPos), EntitySpawnReason.EVENT, null);
                if (level.addFreshEntity(horse)) {
                    horse.addTag(TAG);
                    addBirthTag(horse, now);
                    leader.mount(horse);
                }
            }
        }

        int followers = Math.min(2, Math.max(1, route.size() - 1));
        for (int index = 0; index < followers; index++) {
            BanditEntity follower = DynamicRoadsEntities.BANDIT.get().create(level, EntitySpawnReason.EVENT);
            BlockPos spawn = route.get(Math.min(index + 1, route.size() - 1));
            if (follower == null || !place(level, follower, spawn)) {
                continue;
            }
            follower.configureGang(gangId, false, leader.getUUID(), BanditEntity.Mode.ROAD);
            follower.addTag(TAG);
            follower.finalizeSpawn(level, level.getCurrentDifficultyAt(spawn), EntitySpawnReason.EVENT, null);
            if (level.addFreshEntity(follower)) {
                addBirthTag(follower, now);
            }
        }
        return true;
    }

    private static Mob spawnTraveler(ServerLevel level, EntityType<? extends Mob> type, BlockPos pos, long now) {
        Mob mob = type.create(level, EntitySpawnReason.EVENT);
        if (mob == null || !place(level, mob, pos)) {
            return null;
        }
        mob.finalizeSpawn(level, level.getCurrentDifficultyAt(pos), EntitySpawnReason.EVENT, null);
        mob.setPersistenceRequired();
        mob.addTag(TAG);
        if (mob instanceof Villager villager) {
            villager.setVillagerData(villager.getVillagerData()
                    .withProfession(level.registryAccess(), VillagerProfession.NONE));
        }
        if (mob instanceof WanderingTrader trader) {
            trader.setDespawnDelay(0);
        }
        return level.addFreshEntity(mob) ? mob : null;
    }

    private static boolean place(ServerLevel level, Mob mob, BlockPos pos) {
        mob.snapTo(pos.getX() + 0.5D, pos.getY(), pos.getZ() + 0.5D, 0.0F, 0.0F);
        return safeSpawn(level, pos)
                && level.noCollision(mob)
                && level.getWorldBorder().isWithinBounds(mob.getBoundingBox());
    }

    private static boolean safeSpawn(ServerLevel level, BlockPos pos) {
        ChunkPos chunk = new ChunkPos(
                Math.floorDiv(pos.getX(), 16),
                Math.floorDiv(pos.getZ(), 16)
        );
        return !level.isOutsideBuildHeight(pos)
                && level.getChunkSource().getChunkNow(chunk.x(), chunk.z()) != null
                && level.getWorldBorder().isWithinBounds(pos)
                && level.isPositionEntityTicking(pos)
                && level.getBlockState(pos.below()).isFaceSturdy(level, pos.below(), Direction.UP)
                && level.getBlockState(pos).isAir()
                && level.getBlockState(pos.above()).isAir();
    }

    private static void updateJourneys(ServerLevel level, State state, long now) {
        Iterator<Journey> iterator = state.journeys.values().iterator();
        while (iterator.hasNext()) {
            Journey journey = iterator.next();
            Entity entity = level.getEntity(journey.entityId);
            if (!(entity instanceof Mob mob) || !mob.isAlive()) {
                iterator.remove();
                continue;
            }
            if (mob.getTarget() != null) {
                mob.getNavigation().stop();
                continue;
            }
            if (now < journey.waitUntil) {
                continue;
            }
            if (now >= journey.expires) {
                if (level.getNearestPlayer(mob, 64.0D) == null) {
                    mob.discard();
                } else {
                    journey.expires = now + 600L;
                }
                continue;
            }
            if (mob instanceof WanderingTrader trader && trader.isTrading()) {
                continue;
            }
            BlockPos target = journey.points.get(journey.index);
            if (mob.distanceToSqr(target.getX() + 0.5D, target.getY(), target.getZ() + 0.5D) <= 4.0D) {
                if (++journey.index >= journey.points.size()) {
                    List<BlockPos> next = RoadTravelService.findRoute(level, mob.blockPosition(), 0, 64);
                    if (next.isEmpty()) {
                        journey.index = journey.points.size() - 1;
                        journey.waitUntil = now + 200L;
                        mob.getNavigation().stop();
                        continue;
                    }
                    journey.points = next;
                    journey.index = 0;
                }
                target = journey.points.get(journey.index);
            }
            PathNavigation navigation = mob.getNavigation();
            if (navigation.isDone()) {
                Path path = navigation.createPath(target, 1, 24);
                if (path != null && path.canReach()) {
                    navigation.moveTo(path, mob instanceof Villager || mob instanceof WanderingTrader ? 0.65D : 1.0D);
                } else {
                    journey.waitUntil = now + 40L;
                }
            }
        }
    }

    private static void recoverLoadedTravelers(ServerLevel level, State state) {
        List<Mob> travelers = new ArrayList<>();
        level.getEntities(
                EntityTypeTest.forClass(Mob.class),
                mob -> mob.entityTags().contains(TAG)
                        && !(mob instanceof BanditEntity)
                        && !state.journeys.containsKey(mob.getUUID()),
                travelers,
                MAX_LOADED
        );
        long now = level.getGameTime();
        for (Mob traveler : travelers) {
            List<BlockPos> route = RoadTravelService.findRoute(level, traveler.blockPosition(), 0, 64);
            if (!route.isEmpty()) {
                state.journeys.put(traveler.getUUID(), new Journey(traveler.getUUID(), route, now));
                traveler.setPersistenceRequired();
            }
        }
    }

    private static void cleanup(ServerLevel level, State state, long now) {
        List<Mob> tagged = new ArrayList<>();
        level.getEntities(
                EntityTypeTest.forClass(Mob.class),
                mob -> mob.entityTags().contains(TAG),
                tagged,
                MAX_SERVER_LOADED
        );
        for (Mob mob : tagged) {
            if (mob instanceof BanditEntity || mob.isAlive() && mob.getTarget() != null
                    || level.getNearestPlayer(mob, 64.0D) != null
                    || !expired(mob, now)) {
                continue;
            }
            if (mob.getVehicle() instanceof Horse horse) {
                horse.discard();
            }
            mob.discard();
            state.journeys.remove(mob.getUUID());
        }
    }

    private static boolean expired(Mob mob, long now) {
        for (String tag : mob.entityTags()) {
            if (!tag.startsWith(BIRTH)) {
                continue;
            }
            try {
                long born = Long.parseLong(tag.substring(BIRTH.length()));
                return born >= 0L && now >= born && now - born > ENCOUNTER_LIFETIME;
            } catch (NumberFormatException ignored) {
                return false;
            }
        }
        return false;
    }

    private static void addBirthTag(Mob mob, long now) {
        mob.addTag(BIRTH + now);
    }

    private static int nearbyEncounterCount(ServerLevel level, BlockPos pos) {
        return level.getEntitiesOfClass(
                Mob.class,
                new net.minecraft.world.phys.AABB(pos).inflate(64.0D),
                mob -> mob.entityTags().contains(TAG)
        ).size();
    }

    private static int serverEncounterCount(ServerLevel level) {
        int total = 0;
        for (ServerLevel serverLevel : level.getServer().getAllLevels()) {
            List<Mob> tagged = new ArrayList<>();
            serverLevel.getEntities(
                    EntityTypeTest.forClass(Mob.class),
                    mob -> mob.entityTags().contains(TAG),
                    tagged,
                    MAX_SERVER_LOADED
            );
            total += tagged.size();
            if (total >= MAX_SERVER_LOADED) {
                return total;
            }
        }
        return total;
    }

    private static final class Journey {
        final UUID entityId;
        List<BlockPos> points;
        int index;
        long expires;
        long waitUntil;

        Journey(UUID entityId, List<BlockPos> points, long now) {
            this.entityId = entityId;
            this.points = points;
            this.expires = now + ENCOUNTER_LIFETIME;
        }
    }

    private static final class State {
        final Map<UUID, Journey> journeys = new HashMap<>();
        final Map<UUID, Long> playerCooldowns = new HashMap<>();
        int playerCursor;
        long nextScan;
        long nextUpdate;
    }
}
