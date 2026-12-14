package com.dynamicroads.road.graph;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.resources.Identifier;

import java.util.List;

public record RoadEdge(
        Identifier fromTown,
        Identifier toTown,
        boolean loop,
        int cost,
        List<RoadNode> nodes
) {
    public static final Codec<RoadEdge> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Identifier.CODEC.fieldOf("from").forGetter(RoadEdge::fromTown),
            Identifier.CODEC.fieldOf("to").forGetter(RoadEdge::toTown),
            Codec.BOOL.fieldOf("loop").forGetter(RoadEdge::loop),
            Codec.INT.fieldOf("cost").forGetter(RoadEdge::cost),
            RoadNode.CODEC.listOf().fieldOf("nodes").forGetter(RoadEdge::nodes)
    ).apply(instance, RoadEdge::new));

    public RoadEdge {
        nodes = List.copyOf(nodes);
    }

    public EdgeKey key() {
        return EdgeKey.of(this.fromTown, this.toTown);
    }
}
