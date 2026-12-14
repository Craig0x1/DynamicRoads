package com.dynamicroads.road.town;

import com.mojang.serialization.Codec;

public enum TownStatus {
    PROVISIONAL,
    CONFIRMED;

    public static final Codec<TownStatus> CODEC = Codec.STRING.xmap(
            value -> TownStatus.valueOf(value.toUpperCase(java.util.Locale.ROOT)),
            value -> value.name().toLowerCase(java.util.Locale.ROOT)
    );
}
