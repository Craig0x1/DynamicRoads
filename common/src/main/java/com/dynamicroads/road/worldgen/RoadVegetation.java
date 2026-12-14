package com.dynamicroads.road.worldgen;

import com.dynamicroads.road.RoadNetworkService;
import com.dynamicroads.road.graph.RoadPlacementSnapshot;
import com.dynamicroads.road.town.ProtectedBox;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class RoadVegetation {
    private record Step(BlockPos root, Block trunk, BlockPos pos, int distance) {}

    private static final Map<Long, Set<Step>> pending = new ConcurrentHashMap<>();

    private RoadVegetation() {}

    public static void reset() {
        pending.clear();
    }

    public static boolean pending(long key) {
        return pending.containsKey(key);
    }

    public static void resume(LevelAccessor level, long key, RoadPlacementSnapshot snapshot) {
        var steps = pending.remove(key);
        if (steps != null) remove(level, snapshot, RoadBlockPlacer.ChunkBounds.of(key), List.of(), new ArrayDeque<>(steps));
    }

    static boolean stalk(Block block) {
        return block == Blocks.BAMBOO || block == Blocks.SUGAR_CANE || block == Blocks.CACTUS
                || block == Blocks.VINE || block instanceof DoublePlantBlock;
    }

    static void clear(LevelAccessor level, RoadPlacementSnapshot snapshot, RoadBlockPlacer.ChunkBounds bounds,
                      List<ProtectedBox> protection, BlockPos pos, BlockState state) {
        Block block = state.getBlock();
        boolean trunk = RoadBlockPlacer.isTrunk(block) || state.is(BlockTags.LOGS);
        if (block instanceof LeavesBlock || trunk) clearSnow(level, snapshot, bounds, protection, pos);
        if (stalk(block)) {
            for (BlockPos next = pos.above(); next.getY() <= level.getMaxY() && level.getBlockState(next).is(block);
                 next = next.above()) {
                if (!RoadBlockPlacer.write(level, snapshot, bounds, protection, next, Blocks.AIR.defaultBlockState())) break;
            }
        } else if (trunk && hasCrown(level, bounds, pos, block)) {
            remove(level, snapshot, bounds, protection, new ArrayDeque<>(List.of(new Step(pos, block, pos, 0))));
        }
    }

    private static void clearSnow(LevelAccessor level, RoadPlacementSnapshot snapshot, RoadBlockPlacer.ChunkBounds bounds,
                                  List<ProtectedBox> protection, BlockPos pos) {
        BlockPos above = pos.above();
        if (above.getY() <= level.getMaxY() && level.getBlockState(above).is(Blocks.SNOW)) {
            RoadBlockPlacer.write(level, snapshot, bounds, protection, above, Blocks.AIR.defaultBlockState());
        }
    }

    private static boolean hasCrown(LevelAccessor level, RoadBlockPlacer.ChunkBounds bounds, BlockPos root, Block block) {
        var logs = new ArrayDeque<BlockPos>();
        var seen = new HashSet<BlockPos>();
        logs.add(root);
        seen.add(root);
        while (!logs.isEmpty()) {
            BlockPos log = logs.removeFirst();
            for (BlockPos cursor : BlockPos.betweenClosed(log.offset(-1, -1, -1), log.offset(1, 1, 1))) {
                if (!inRange(level, root, cursor) || !bounds.contains(cursor.getX(), cursor.getZ())
                        || seen.contains(cursor)) continue;
                BlockState state = level.getBlockState(cursor);
                if (state.getBlock() instanceof LeavesBlock && !state.getValue(LeavesBlock.PERSISTENT)) return true;
                if (state.is(block)) {
                    BlockPos next = cursor.immutable();
                    seen.add(next);
                    logs.addLast(next);
                }
            }
        }
        return false;
    }

    private static boolean inRange(LevelAccessor level, BlockPos root, BlockPos pos) {
        return pos.getY() >= Math.max(level.getMinY(), root.getY() - 12)
                && pos.getY() <= Math.min(level.getMaxY(), root.getY() + 64)
                && Math.abs(pos.getX() - root.getX()) <= 10 && Math.abs(pos.getZ() - root.getZ()) <= 10;
    }

    private static void remove(LevelAccessor level, RoadPlacementSnapshot snapshot, RoadBlockPlacer.ChunkBounds bounds,
                               List<ProtectedBox> protection, ArrayDeque<Step> queue) {
        Set<BlockPos> visited = new HashSet<>();
        Map<Long, Set<Step>> frontier = new HashMap<>();
        var foliage = new ArrayDeque<Step>();
        while (!queue.isEmpty() || !foliage.isEmpty()) {
            boolean tracingWood = !queue.isEmpty();
            Step step = tracingWood ? queue.removeFirst() : foliage.removeFirst();
            BlockPos pos = step.pos();
            BlockPos root = step.root();
            if (!inRange(level, root, pos)) continue;
            if (!bounds.contains(pos.getX(), pos.getZ())) {
                long key = ChunkPos.pack(pos.getX() >> 4, pos.getZ() >> 4);
                frontier.computeIfAbsent(key, ignored -> new HashSet<>()).add(step);
                continue;
            }
            if (!RoadBlockPlacer.isWritable(bounds, snapshot, protection, pos)) continue;
            BlockState state = level.getBlockState(pos);
            if (state.hasBlockEntity()) continue;
            if (state.is(Blocks.VINE) || state.is(Blocks.COCOA)) {
                for (BlockPos hanging = pos; hanging.getY() >= level.getMinY() && level.getBlockState(hanging).is(state.getBlock());
                     hanging = hanging.below()) {
                    if (!RoadBlockPlacer.write(level, snapshot, bounds, protection, hanging, Blocks.AIR.defaultBlockState())) break;
                }
                continue;
            }
            boolean wood = state.is(step.trunk()) && step.distance() <= 1;
            boolean leaf = state.getBlock() instanceof LeavesBlock && !state.getValue(LeavesBlock.PERSISTENT)
                    && state.getValue(LeavesBlock.DISTANCE) >= step.distance();
            if (leaf && tracingWood) {
                foliage.addLast(step);
                continue;
            }
            if ((!wood && !leaf) || !visited.add(pos)) continue;
            if (!RoadBlockPlacer.write(level, snapshot, bounds, protection, pos, state.getFluidState().createLegacyBlock())) continue;
            clearSnow(level, snapshot, bounds, protection, pos);
            if (leaf && step.distance() >= 6) continue;
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dy = -1; dy <= 1; dy++) {
                        int moves = Math.abs(dx) + Math.abs(dy) + Math.abs(dz);
                        if (moves == 0 || moves > 1 && !wood) continue;
                        BlockPos next = pos.offset(dx, dy, dz);
                        if (!visited.contains(next)) {
                            var destination = wood ? queue : foliage;
                            destination.addLast(new Step(root, step.trunk(), next, wood ? 1 : step.distance() + 1));
                        }
                    }
                }
            }
        }
        if (level instanceof WorldGenLevel region && region.getLevel().dimension().equals(Level.OVERWORLD)) {
            frontier.forEach((key, steps) -> {
                pending.merge(key, steps, (previous, next) -> {
                    previous.addAll(next);
                    return previous;
                });
                RoadNetworkService.queuePlacement(region.getLevel(), key);
            });
        }
    }
}
