package com.dynamicroads.road.graph;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;

public record RoadNode(int x, int y, int z, NodeKind kind, String biome, int clearance) {
    public RoadNode(int x, int y, int z, NodeKind kind) {
        this(x, y, z, kind, "", 0);
    }

    public static final Codec<RoadNode> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.INT.fieldOf("x").forGetter(RoadNode::x),
            Codec.INT.fieldOf("y").forGetter(RoadNode::y),
            Codec.INT.fieldOf("z").forGetter(RoadNode::z),
            NodeKind.CODEC.fieldOf("kind").forGetter(RoadNode::kind),
            Codec.STRING.optionalFieldOf("biome", "").forGetter(RoadNode::biome),
            Codec.INT.optionalFieldOf("clearance", 0).forGetter(RoadNode::clearance)
    ).apply(instance, RoadNode::new));

    public BlockPos pos() {
        return new BlockPos(this.x, this.y, this.z);
    }

    public ChunkPos chunkPos() {
        return new ChunkPos(Math.floorDiv(this.x, 16), Math.floorDiv(this.z, 16));
    }

    public long chunkKey() {
        return ChunkPos.pack(Math.floorDiv(this.x, 16), Math.floorDiv(this.z, 16));
    }

    public long blockKey() {
        return blockKey(this.x, this.z);
    }

    public static long blockKey(int x, int z) {
        return ((long) x << 32) ^ (z & 0xFFFFFFFFL);
    }

    public boolean isBridge() {
        return this.kind == NodeKind.BRIDGE;
    }
}
