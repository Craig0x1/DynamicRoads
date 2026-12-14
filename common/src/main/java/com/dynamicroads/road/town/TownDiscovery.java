package com.dynamicroads.road.town;

import com.dynamicroads.DynamicRoads;
import com.dynamicroads.road.RoadConfig;
import com.dynamicroads.road.path.TerrainSampler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.pools.SinglePoolElement;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Finds town structures without populating distant chunks.
 */
public final class TownDiscovery {
    public static final TagKey<Structure> CONNECTABLE_TOWNS =
            TagKey.create(
                    Registries.STRUCTURE,
                    Identifier.fromNamespaceAndPath(DynamicRoads.NETWORK_NAMESPACE, "connectable_towns")
            );

    private TownDiscovery() {
    }

    /**
     * Predicts random-spread structure starts around a chunk. This is deliberately conservative:
     * only random-spread town sets are considered and no chunk is generated or loaded.
     */
    public static List<TownSnapshot> predictNearby(ServerLevel level, ChunkPos origin, int radiusChunks,
                                                   TerrainSampler terrain) {
        Set<ResourceKey<Structure>> allowed = allowedStructureKeys(level);
        if (allowed.isEmpty()) {
            return List.of();
        }

        HolderLookup.RegistryLookup<StructureSet> structureSets =
                level.registryAccess().lookupOrThrow(Registries.STRUCTURE_SET);
        ChunkGeneratorStructureState structureState = level.getChunkSource().getGeneratorState();
        Map<Long, TownSnapshot> predictions = new LinkedHashMap<>();
        long seed = level.getSeed();
        int radius = Math.max(16, Math.min(512, radiusChunks));
        int originChunkX = Math.floorDiv(origin.getMinBlockX(), 16);
        int originChunkZ = Math.floorDiv(origin.getMinBlockZ(), 16);

        for (Holder.Reference<StructureSet> setHolder : structureSets.listElements().toList()) {
            StructureSet set = setHolder.value();
            boolean containsTown = set.structures().stream().anyMatch(entry ->
                    entry.structure().unwrapKey().map(allowed::contains).orElse(false));
            if (!containsTown || !(set.placement() instanceof RandomSpreadStructurePlacement spread)) {
                continue;
            }

            int spacing = Math.max(1, spread.spacing());
            int minimumGridX = Math.floorDiv(originChunkX - radius, spacing) - 1;
            int maximumGridX = Math.floorDiv(originChunkX + radius, spacing) + 1;
            int minimumGridZ = Math.floorDiv(originChunkZ - radius, spacing) - 1;
            int maximumGridZ = Math.floorDiv(originChunkZ + radius, spacing) + 1;

            for (int gridX = minimumGridX; gridX <= maximumGridX; gridX++) {
                for (int gridZ = minimumGridZ; gridZ <= maximumGridZ; gridZ++) {
                    ChunkPos candidateChunk = candidateInCell(spread, seed, gridX, gridZ);
                    if (!spread.isStructureChunk(structureState, candidateChunk.x(), candidateChunk.z())) {
                        continue;
                    }
                    BlockPos locate = spread.getLocatePos(candidateChunk);
                    int candidateX = locate.getX();
                    int candidateZ = locate.getZ();
                    if (Math.abs(candidateX - origin.getMinBlockX()) > radius * 16
                            || Math.abs(candidateZ - origin.getMinBlockZ()) > radius * 16) {
                        continue;
                    }

                    int surface = terrain.sample(candidateX, candidateZ).surfaceY();
                    var biome = terrain.noiseBiome(candidateX, surface, candidateZ);
                    Identifier structureId = set.structures().stream()
                            .map(StructureSet.StructureSelectionEntry::structure)
                            .filter(entry -> biome.isEmpty() || entry.value().biomes().contains(biome.get()))
                            .flatMap(holder -> holder.unwrapKey().stream())
                            .filter(allowed::contains)
                            .map(ResourceKey::identifier)
                            .findFirst()
                            .orElse(null);
                    if (structureId == null) {
                        continue;
                    }

                    BlockPos center = new BlockPos(candidateX, surface, candidateZ);
                    Identifier id = TownSnapshot.createId(
                            structureId,
                            Math.floorDiv(center.getX(), 16),
                            Math.floorDiv(center.getZ(), 16)
                    );
                    TownSnapshot prediction = new TownSnapshot(
                            id,
                            structureId,
                            center,
                            center.getX() - 48,
                            center.getZ() - 48,
                            center.getX() + 48,
                            center.getZ() + 48,
                            TownStatus.PROVISIONAL,
                            List.of()
                    );
                    long chunkKey = ChunkPos.pack(
                            Math.floorDiv(center.getX(), 16),
                            Math.floorDiv(center.getZ(), 16)
                    );
                    predictions.putIfAbsent(chunkKey, prediction);
                }
            }
        }

        return List.copyOf(predictions.values());
    }

    static ChunkPos candidateInCell(RandomSpreadStructurePlacement spread, long seed, int gridX, int gridZ) {
        return spread.getPotentialStructureChunk(seed, gridX * spread.spacing(), gridZ * spread.spacing());
    }

    public static Optional<TownSnapshot> fromStructureStart(ServerLevel level, StructureStart start) {
        Set<ResourceKey<Structure>> allowed = allowedStructureKeys(level);
        ResourceKey<Structure> structureKey = level.registryAccess()
                .lookupOrThrow(Registries.STRUCTURE)
                .listElements()
                .filter(holder -> holder.value() == start.getStructure())
                .findFirst()
                .flatMap(Holder.Reference::unwrapKey)
                .orElse(null);
        if (structureKey == null || !allowed.contains(structureKey)) {
            return Optional.empty();
        }

        BoundingBox bounds = start.getBoundingBox();
        List<ProtectedBox> buildings = new ArrayList<>();
        BlockPos meetingPoint = null;
        List<BlockPos> streetCenters = new ArrayList<>();

        for (StructurePiece piece : start.getPieces()) {
            String description = description(piece);
            boolean streetPiece = isStreetDescription(description);
            if (isMeetingDescription(description)) {
                meetingPoint = structureFloorCenter(piece);
            } else if (streetPiece) {
                streetCenters.add(structureFloorCenter(piece));
            }
            if (!streetPiece) {
                buildings.add(ProtectedBox.from(piece.getBoundingBox()));
            }
        }

        if (meetingPoint == null && !streetCenters.isEmpty()) {
            BlockPos boundsCenter = bounds.getCenter();
            meetingPoint = streetCenters.stream()
                    .min(java.util.Comparator.comparingInt(pos ->
                            Math.abs(pos.getX() - boundsCenter.getX())
                                    + Math.abs(pos.getZ() - boundsCenter.getZ())))
                    .orElse(null);
        }

        int centerX = meetingPoint != null ? meetingPoint.getX() : bounds.getCenter().getX();
        int centerZ = meetingPoint != null ? meetingPoint.getZ() : bounds.getCenter().getZ();
        BlockPos center = meetingPoint != null
                ? new BlockPos(centerX, meetingPoint.getY(), centerZ)
                : groundCenter(level, centerX, centerZ);
        Identifier structureId = structureKey.identifier();
        Identifier id = TownSnapshot.createId(
                structureId,
                start.getChunkPos().x(),
                start.getChunkPos().z()
        );

        return Optional.of(new TownSnapshot(
                id,
                structureId,
                center,
                bounds.minX(),
                bounds.minZ(),
                bounds.maxX(),
                bounds.maxZ(),
                TownStatus.CONFIRMED,
                buildings
        ));
    }

    public static boolean isConnectableTown(ServerLevel level, Structure structure) {
        Set<ResourceKey<Structure>> allowed = allowedStructureKeys(level);
        ResourceKey<Structure> key = level.registryAccess()
                .lookupOrThrow(Registries.STRUCTURE)
                .listElements()
                .filter(holder -> holder.value() == structure)
                .findFirst()
                .flatMap(Holder.Reference::unwrapKey)
                .orElse(null);
        return key != null && allowed.contains(key);
    }

    /** Building pieces only; street and meeting pieces remain traversable road anchors. */
    public static List<ProtectedBox> protectedTownBoxes(StructureStart start) {
        List<ProtectedBox> boxes = new ArrayList<>();
        for (StructurePiece piece : start.getPieces()) {
            String description = description(piece);
            if (!isStreetDescription(description)) {
                boxes.add(ProtectedBox.from(piece.getBoundingBox()));
            }
        }
        return List.copyOf(boxes);
    }

    /** Full piece protection for non-town structures encountered during world generation. */
    public static List<ProtectedBox> allStructureBoxes(StructureStart start) {
        return start.getPieces().stream()
                .map(StructurePiece::getBoundingBox)
                .map(ProtectedBox::from)
                .toList();
    }

    private static Set<ResourceKey<Structure>> allowedStructureKeys(ServerLevel level) {
        HolderLookup.RegistryLookup<Structure> lookup =
                level.registryAccess().lookupOrThrow(Registries.STRUCTURE);
        Set<ResourceKey<Structure>> allowed = new LinkedHashSet<>();
        collectTag(lookup, CONNECTABLE_TOWNS, allowed);

        for (Identifier explicit : RoadConfig.get().configuredStructureIds()) {
            ResourceKey<Structure> key = ResourceKey.create(Registries.STRUCTURE, explicit);
            if (lookup.get(key).isPresent()) {
                allowed.add(key);
            }
        }
        return Set.copyOf(allowed);
    }

    private static void collectTag(
            HolderLookup.RegistryLookup<Structure> lookup,
            TagKey<Structure> tag,
            Set<ResourceKey<Structure>> destination
    ) {
        lookup.get(tag).ifPresent(named -> named.stream()
                .flatMap(holder -> holder.unwrapKey().stream())
                .forEach(destination::add));
    }

    private static BlockPos groundCenter(ServerLevel level, int x, int z) {
        int surface = level.getChunkSource().getGenerator().getFirstFreeHeight(
                x,
                z,
                Heightmap.Types.WORLD_SURFACE_WG,
                level,
                level.getChunkSource().randomState()
        );
        return new BlockPos(x, surface - 1, z);
    }

    private static BlockPos structureFloorCenter(StructurePiece piece) {
        BoundingBox box = piece.getBoundingBox();
        BlockPos center = box.getCenter();
        return new BlockPos(center.getX(), box.minY(), center.getZ());
    }

    private static boolean isStreetDescription(String description) {
        return description.contains("street")
                || description.contains("path")
                || description.contains("road")
                || description.contains("crossroad")
                || description.contains("junction")
                || description.contains("meeting")
                || description.contains("terminator")
                || description.contains("town_center")
                || description.contains("town center")
                || description.contains("well");
    }

    private static boolean isMeetingDescription(String description) {
        return description.contains("meeting")
                || description.contains("town_center")
                || description.contains("town center")
                || description.contains("well");
    }

    private static String description(StructurePiece piece) {
        if (piece instanceof PoolElementStructurePiece pooled
                && pooled.getElement() instanceof SinglePoolElement single) {
            return single.getTemplateLocation().toString().toLowerCase(Locale.ROOT);
        }
        return piece.toString().toLowerCase(Locale.ROOT);
    }
}
