package com.dynamicroads.command;

import com.dynamicroads.road.graph.RoadNetworkSavedData;
import com.dynamicroads.road.RoadNetworkService;
import com.dynamicroads.road.worldgen.RoadPalette;
import dev.architectury.event.events.common.CommandRegistrationEvent;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.Permissions;

public final class DynamicRoadsCommand {
    private static boolean initialized;

    private DynamicRoadsCommand() {
    }

    public static synchronized void init() {
        if (initialized) {
            return;
        }
        initialized = true;
        CommandRegistrationEvent.EVENT.register((dispatcher, context, selection) ->
                dispatcher.register(Commands.literal("dynamicroads")
                        .requires(Commands.hasPermission(new PermissionCheck.Require(
                                Permissions.COMMANDS_GAMEMASTER)))
                        .then(Commands.literal("status").executes(command -> {
                            var level = command.getSource().getServer().overworld();
                            if (level == null) {
                                command.getSource().sendFailure(Component.literal("Overworld unavailable"));
                                return 0;
                            }
                            RoadNetworkSavedData data = RoadNetworkSavedData.get(level);
                            var towns = data.townsSnapshot();
                            var edges = data.edgesSnapshot();
                            var desiredEdges = data.desiredNetworkEdges();
                            var plannedKeys = data.edgeKeys();
                            int desired = desiredEdges.size();
                            int loadedNodes = 0;
                            int builtNodes = 0;
                            for (var edge : edges) {
                                for (var node : edge.nodes()) {
                                    var chunk = level.getChunkSource().getChunkNow(
                                            node.chunkPos().x(),
                                            node.chunkPos().z()
                                    );
                                    if (chunk == null) {
                                        continue;
                                    }
                                    loadedNodes++;
                                    if (isBuiltNear(chunk, node)) {
                                        builtNodes++;
                                    }
                                }
                            }
                            int loadedNodeCount = loadedNodes;
                            int builtNodeCount = builtNodes;
                            command.getSource().sendSuccess(() -> Component.literal(
                                    "DynamicRoads: towns=" + towns.size()
                                            + ", plannedEdges=" + edges.size()
                                            + ", desiredEdges=" + desired
                                            + ", inFlight=" + RoadNetworkService.inFlight(level)
                                            + ", loadedNodes=" + loadedNodeCount
                                            + ", builtNodes=" + builtNodeCount
                            ), false);
                            for (var town : towns.stream().limit(20).toList()) {
                                command.getSource().sendSuccess(() -> Component.literal(
                                        " - " + town.id() + " " + town.status()
                                                + " @ " + town.center().toShortString()
                                ), false);
                            }
                            for (var edge : desiredEdges.stream().limit(20).toList()) {
                                command.getSource().sendSuccess(() -> Component.literal(
                                        " edge " + edge
                                                + (plannedKeys.contains(edge) ? " PLANNED" : " PENDING")
                                ), false);
                            }
                            return towns.size();
                        }))
                ));
    }

    private static boolean isBuiltNear(
            net.minecraft.world.level.chunk.LevelChunk chunk,
            com.dynamicroads.road.graph.RoadNode node
    ) {
        for (int offset = -8; offset <= 8; offset++) {
            var pos = node.pos().above(offset);
            if (pos.getY() >= chunk.getMinY()
                    && pos.getY() < chunk.getMaxY()
                    && RoadPalette.isExistingStreet(chunk.getBlockState(pos))) {
                return true;
            }
        }
        return false;
    }
}
