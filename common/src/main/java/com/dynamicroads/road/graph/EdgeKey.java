package com.dynamicroads.road.graph;

import net.minecraft.resources.Identifier;

public record EdgeKey(Identifier first, Identifier second) {
    public EdgeKey {
        if (first.toString().compareTo(second.toString()) > 0) {
            Identifier originalFirst = first;
            first = second;
            second = originalFirst;
        }
    }

    public static EdgeKey of(Identifier first, Identifier second) {
        return new EdgeKey(first, second);
    }
}
