# DynamicRoads project overview

## Purpose

DynamicRoads is an Architectury multiloader Minecraft mod targeting Minecraft 26.3 and 26.4. It
discovers connectable settlements, builds a persistent all-town road graph, plans roads without
loading chunks on the server tick thread, and places biome-appropriate roads and modular bridges
as chunks become available.

The mod ID is `dynamicroads` and the shared Java package is `com.dynamicroads`.

## Modules

| Module | Responsibility |
| --- | --- |
| `common` | Routing, town discovery, graph persistence, worldgen placement, entities, encounters, travel, commands, and config |
| `fabric` | Fabric entrypoint, lifecycle forwarding, client entrypoint, and Fabric metadata |
| `neoforge` | NeoForge entrypoint, lifecycle forwarding, client entrypoint, and NeoForge metadata |

`common` contains no direct Fabric or NeoForge imports. Loader-specific lifecycle events are
forwarded into the shared `DynamicRoadsLifecycle` facade. Architectury supplies the multiloader
worldgen integration.

## Runtime lifecycle

1. The loader entrypoint configures `RoadConfig`.
2. Server start loads `RoadNetworkSavedData`, invalidates geometry when the road/route contract
   changes, refreshes the immutable placement snapshot, and begins graph planning.
3. Every server tick drains a bounded placement queue and ticks road encounters.
4. Village prediction runs on join, after movement of a quarter of the prediction radius
   from the last scan, and periodically. Pass chunk coordinates (cell index times spacing)
   to vanilla random spread and check candidate biomes against each structure. Predictions
   are provisional until a structure start confirms them. Replan after discovery completes.
5. Chunk-load and worldgen-feature callbacks place roads only in chunks that are already loaded.
6. Server stop clears all in-memory queues and scheduler state.

## Town discovery

Connectable towns come from three sources:

- vanilla and modded structures in `#dynamicroads:connectable_towns`
- discovered structure starts carrying a supported town tag
- explicit structure IDs in `connectableStructureIds`

The mod does not require vanilla-village checks. Probed town candidates are stored provisionally
and replaced by a confirmed structure start when one is discovered nearby. Town snapshots contain
the ground-snapped center, horizontal bounds, structure ID, confirmation status, and protected
building boxes.

## Road graph

`RoadNetworkSavedData` is codec-backed Overworld saved data. It persists towns, edges, centerline
nodes, processed chunk revisions, road width, geometry version, and route version.

The graph starts as a deterministic minimum spanning tree. As towns appear, completed connections
are retained and the shortest links between remaining components are added. Confirmation changes
to village bounds do not redraw roads when the center moves at most 32 blocks. Stale jobs are
discarded if their connection is no longer needed. The default minimum town degree is
one: the network stays fully connected, every settlement gets an exit, and redundant nearby loops
do not create two parallel trails between the same part of the map. Disconnected island clusters
still receive a component-bridging edge when a safe crossing exists.

All mutable saved-data operations are synchronized. The background planner receives immutable town
snapshots, completed edges, terrain samples, and occupied reuse cells; it never reads or writes the live graph.
Approaches to a common town can share a road, including its bridges, when they run within 24
blocks horizontally and six vertically for at least 48 steps and meet at a walkable land junction.
Already processed chunks along the shared stretch stay processed away from the new branch.

## Route planning

Each edge is planned in these stages:

1. Choose a village exit toward the destination. Existing occupied road cells are checked, so a
   later road selects a separate gate instead of tracing the first road out of town.
2. Route from the town center to that exterior gate in one-block steps, treating protected
   buildings as obstacles. This keeps village water crossings as dense as the macro route.
3. Back flooded gates up to the nearest dry point on the local path. If the entire exit
   is flooded, try alternate headings in 45-degree increments. Try a direct corridor
   with water detours. Reuse noise samples within each planning job.
4. Densify the final centerline before inspecting it, so narrow rivers cannot fall between coarse
   samples.
5. Reject unsafe ocean, lake, or river crossings above 100 blocks.
6. Scan dry drops of at least three blocks for a land rim within 100 blocks and one block of
   the starting elevation. Check the direct ray before bridging. If the resulting corridor
   crosses a cliff, needs excessive grading or meets wide water, search a sparse 24-block
   lattice for dry anchors on longer trips. Check the densified result again, excluding
   unsafe terrain on subsequent attempts. Detailed slope-aware A* is limited to 256 queue
   pops as a final land fallback. An unsafe route is rejected rather than forced through.
7. Rebuild every bridge span as one level, straight centerline between its land abutments. The
   bridge deck uses the higher planned bank grade and is kept above the sampled water surface.
8. Smooth only land grades. Isolated one-column divots and spikes are median-filtered and adjacent
   land heights are limited by the configured maximum grade. On slopes rising at least two
   blocks over four road steps, the planner can recess the road one block. It skips already
   adjusted heights, keeps four steps clear of bridges, and respects the grade limit.
9. Splice the smoothed macro route to the two through-town stubs and persist one continuous edge.

No planner stage calls `ServerLevel.getBlockState`, `getChunk`, or the live heightmap API.
`TerrainSampler` uses `RandomState` for `WORLD_SURFACE_WG` and `OCEAN_FLOOR_WG`.
Vanilla 26.4 reads both heights from one noise column; 26.3 and custom generators use
`ChunkGenerator.getFirstFreeHeight` for each type. Failed jobs immediately release their
slot to other routes. Loaded road chunks nearest players are placed first, up to four per tick.

## Paving, lamps and vegetation

`roadStyle` in `config/dynamicroads.json` defaults to `auto`. Within 128 horizontal blocks
of the nearest town, ordinary roads use that town's stable gravel, red brick, village,
medieval or stone palette. Desert, swamp, ice, bamboo, cherry, cave and shoreline surfaces
have their own materials. Elsewhere the classic open-country walking line is 70% dirt path,
20% coarse dirt and 10% cobblestone. Outer lanes use 50/30/15/5 main, secondary, edge and
accent thresholds. Steps use uphill-facing stairs or slabs at multi-directional rises.

To force a paving palette on newly placed roads, replace `auto` with one of:

- `trail`, `forest`, `village`, `stone_road`, `gravel_road`, `red_brick`, `medieval`
- `mountain`, `cliffside`, `cave`, `desert`, `desert_ruin`, `badlands`, `swamp`, `mud_brick`
- `ruin`, `taiga`, `dark_forest`, `ice`, `boardwalk`, `cherry`, `bamboo_walk`
- `cottage`, `modern`, `farm`, `ancient`, `cabin`, `nether_trail`, `nether_road`

These are material themes, not new dimensions or structures. Nether themes are opt-in;
the network still runs in the Overworld. Roadside lamp candidates alternate sides every
16 blocks within 96 horizontal blocks of a town center, every 32 out to 192, every 64
out to 320, and every 128 beyond that or without known towns. When roadside post bases
would be less than ten blocks apart, the lower centerline block key takes priority, even
across chunk borders. This uses the road snapshot, not neighboring world reads. Only the closest band
includes signs; the outer two use single hooks. Local wood and stone palettes dress six deterministic silhouettes: twin grindstone
lamps, a chain bracket, a staggered two-sign waymarker, a gabled double lamp, a simple hook,
and a shuttered lantern box. The full footprint must fit in unprotected, dry space in the
target chunk. A compact hook is tried instead of clipping an arm; if no orientation fits,
the post is skipped. Changing styles does not repaint saved roads.

Cutting a trunk follows connected logs through bends and branches to find a natural crown.
The bounded clearing pass traces wood before foliage, preserving persistent leaves.
Road writes suppress drops and neighbor shape cascades instead of deleting nearby item
entities. Cutting tall plants clears the remaining stalk. High
canopies over an unobstructed road stay intact. Cross-border cleanup is queued in memory
until the target chunk is loaded and shares the four-chunk tick budget. It is not saved
across server restarts.

## Placement snapshot

`RoadPlacementSnapshot` is immutable and indexed by chunk. It also precomputes:

- a deterministic tangent for every centerline node
- bridge-run anchor, axis, lateral steps, length, bank offsets, regional biome, maximum
  clearance and proximity to the nearest town for every bridge node
- protected town building boxes

Pre-indexing bridge runs keeps chunk placement linear and makes every chunk choose the same bridge
design and module boundaries for a crossing.

## Worldgen placement

The `dynamicroads:road` feature is injected through Fabric/NeoForge biome modifications. Placement
also has a bounded chunk-load fallback and near-player replay queue.

Placement is clipped to the target chunk and is idempotent. It:

- assigns each roadbed column to its nearest centerline node before feathering shoulders,
  using a rounded brush four blocks wide by default (configurable from three to five blocks)
- follows smoothed land grades and fills foundations beneath shallow depressions
- cuts through foliage, snow, ice, logs, and natural ground where safe
- embeds roads beneath tree canopies instead of placing them on top
- refuses to overwrite block entities, protected town pieces, barriers, or bedrock
- grades each shoulder column once from the nearest lane, out to three blocks
- removes snow resting on cleared trunks and leaves, preserving intact canopy
- levels bridge landings and opens side rails for turning approaches
- assembles decks, abutments, variable bays, rails, lanterns, roofs, and grounded piers

At most four loaded chunks are processed per tick. Missing chunks are never loaded to complete a
road; their feature or chunk-load fallback handles placement later.

## Modular bridges

`BridgeDesignCatalog` combines 20 asset-based designs with five photo-inspired arch designs. Designs are
assemblies rather than fixed schematics:

- land ramp/abutment modules
- repeated deck/rail bays
- pier modules at design-specific spacing
- beam, trestle, arch, double-arch, viaduct, rope, ruined, or covered forms
- optional roof, post, and lantern modules

Short crossings collapse to one or two bays; longer crossings vary their spacing and rise. See
[bridge-designs.md](bridge-designs.md).

## Entities and travel

Bandit leaders and followers persist gang membership in entity NBT. Bandit goals use the road graph
for road following and ambush behavior, with mounted-control and dismount handling. Traveling
villagers, wandering traders, and patrols query the persisted network for waypoint travel and
transition between travel, town stops, and combat/flee behavior. Encounter cleanup is bounded to
avoid leaked waiting entities.

## Configuration

Runtime options live in `config/dynamicroads.json`. Important groups include:

- discovery radius and prediction radius
- maximum local connection distance
- concurrent planner jobs and retry interval
- road width and maximum land grade
- river depth, bridge depth, and maximum ocean/water crossing
- terrain-break minimum drop and descent scan width
- connectable structure IDs and existing-chunk retrofit opt-in

Config schema 10 preserves version 9 settings. Route version 10 invalidates old geometry so
new bridge nodes carry noise biome and clearance data across restarts.
Geometry version 11 clears placement markers without deleting version 10 routes. Placement
fills missing columns on older two-block village paths and keeps the original bridge design
selection while measuring deck, roof, and support offsets in blocks.

## Verification

The shared test suite covers:

- all-town graph connectivity and acyclic tree sizing
- path continuity and bridge-run straightness
- narrow-river and terrain-break detection
- dry-canyon and above-water bridge deck levels
- land-grade smoothing
- distinct village exits when an existing exit is occupied
- chunk clipping, town protection, snow/canopy embedding, bridge supports, and all 25 bridge
  designs
- config migration and lifecycle guards

Both loader modules compile against the 26.3 and 26.4 dependency lanes.
