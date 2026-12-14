package com.dynamicroads.road.graph;

import com.mojang.serialization.Codec;

import java.util.Locale;

public enum NodeKind {
    SURFACE,
    TOWN_STREET,
    TOWN_CENTER,
    BRIDGE;

    public static final Codec<NodeKind> CODEC = Codec.STRING.xmap(
            value -> NodeKind.valueOf(value.toUpperCase(Locale.ROOT)),
            value -> value.name().toLowerCase(Locale.ROOT)
    );
}
