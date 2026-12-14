package com.dynamicroads.road.town;

import com.dynamicroads.DynamicRoads;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;

import java.util.List;

public record TownSnapshot(
        Identifier id,
        Identifier structureId,
        BlockPos center,
        int minX,
        int minZ,
        int maxX,
        int maxZ,
        TownStatus status,
        List<ProtectedBox> buildings
) {
    public static final Codec<TownSnapshot> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Identifier.CODEC.fieldOf("id").forGetter(TownSnapshot::id),
            Identifier.CODEC.fieldOf("structure").forGetter(TownSnapshot::structureId),
            BlockPos.CODEC.fieldOf("center").forGetter(TownSnapshot::center),
            Codec.INT.fieldOf("min_x").forGetter(TownSnapshot::minX),
            Codec.INT.fieldOf("min_z").forGetter(TownSnapshot::minZ),
            Codec.INT.fieldOf("max_x").forGetter(TownSnapshot::maxX),
            Codec.INT.fieldOf("max_z").forGetter(TownSnapshot::maxZ),
            TownStatus.CODEC.fieldOf("status").forGetter(TownSnapshot::status),
            ProtectedBox.CODEC.listOf().optionalFieldOf("buildings", List.of())
                    .forGetter(TownSnapshot::buildings)
    ).apply(instance, TownSnapshot::new));

    public TownSnapshot {
        buildings = List.copyOf(buildings);
    }

    public static Identifier createId(Identifier structureId, int chunkX, int chunkZ) {
        String path = "town/"
                + structureId.getNamespace()
                + "/"
                + structureId.getPath()
                + "/"
                + chunkX
                + "/"
                + chunkZ;
        return Identifier.fromNamespaceAndPath(DynamicRoads.MOD_ID, path);
    }

    public TownSnapshot withId(Identifier replacementId) {
        return new TownSnapshot(
                replacementId,
                this.structureId,
                this.center,
                this.minX,
                this.minZ,
                this.maxX,
                this.maxZ,
                this.status,
                this.buildings
        );
    }

    public boolean isInsideHorizontal(int x, int z) {
        return x >= this.minX && x <= this.maxX && z >= this.minZ && z <= this.maxZ;
    }

    public boolean protects(int x, int y, int z) {
        return ProtectedBox.blocked(this.buildings, x, y, z, 0);
    }

    public BlockPos centerAt(int y) {
        return new BlockPos(this.center.getX(), y, this.center.getZ());
    }

    public int width() {
        return this.maxX - this.minX + 1;
    }

    public int depth() {
        return this.maxZ - this.minZ + 1;
    }
}
