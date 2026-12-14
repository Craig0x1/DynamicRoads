package com.dynamicroads.road.town;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

import java.util.List;

public record ProtectedBox(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
    public static final Codec<ProtectedBox> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.INT.fieldOf("min_x").forGetter(ProtectedBox::minX),
            Codec.INT.fieldOf("min_y").forGetter(ProtectedBox::minY),
            Codec.INT.fieldOf("min_z").forGetter(ProtectedBox::minZ),
            Codec.INT.fieldOf("max_x").forGetter(ProtectedBox::maxX),
            Codec.INT.fieldOf("max_y").forGetter(ProtectedBox::maxY),
            Codec.INT.fieldOf("max_z").forGetter(ProtectedBox::maxZ)
    ).apply(instance, ProtectedBox::new));

    public ProtectedBox {
        if (minX > maxX || minY > maxY || minZ > maxZ) {
            throw new IllegalArgumentException("Invalid protected box");
        }
    }

    public static ProtectedBox from(BoundingBox box) {
        return new ProtectedBox(
                box.minX(),
                box.minY(),
                box.minZ(),
                box.maxX(),
                box.maxY(),
                box.maxZ()
        );
    }

    public boolean contains(int x, int y, int z) {
        return x >= this.minX && x <= this.maxX
                && y >= this.minY && y <= this.maxY
                && z >= this.minZ && z <= this.maxZ;
    }

    public boolean intersectsXZ(int otherMinX, int otherMinZ, int otherMaxX, int otherMaxZ) {
        return this.maxX >= otherMinX && this.minX <= otherMaxX
                && this.maxZ >= otherMinZ && this.minZ <= otherMaxZ;
    }

    public ProtectedBox inflate(int amount) {
        return new ProtectedBox(
                this.minX - amount,
                this.minY - amount,
                this.minZ - amount,
                this.maxX + amount,
                this.maxY + amount,
                this.maxZ + amount
        );
    }

    public static boolean blocked(
            List<ProtectedBox> boxes,
            int x,
            int y,
            int z,
            int inflation
    ) {
        for (ProtectedBox box : boxes) {
            if (box.inflate(inflation).contains(x, y, z)) {
                return true;
            }
        }
        return false;
    }
}
