# Modular bridge designs

Each design uses the same structural modules:

- two bank abutments and ramps
- coordinate-seeded bays with jittered interior boundaries and fixed bank anchors
- edge rails, posts, and optional lantern bays
- central and edge pier modules at a design-specific spacing
- optional arch/truss ribs
- optional covered-gallery post and roof bays

Every design can collapse to a short single-bay crossing or expand across a long crossing. The
bridge centerline is never splined: it is a single level axis from the first land abutment to the
opposite land abutment. Land roads are smoothed separately and join that axis at the abutments.

`BridgeSection` varies parabolic rib depth and pier thickness with clearance and bay width.
Wilderness decks have three walking lanes between two rails. Within 128 horizontal blocks
of a town, measured at midspan, the civic tier adds one walking lane and more frequent
lighting. Standard decks with ribs are three to four blocks deep. The five photo-inspired
arches extend their outer ribs farther down where clearance allows, with level walking
surfaces and ground-reaching piers. Towers and gates leave three blocks of headroom.
Elsewhere weathered beams and sparser lights preserve a continuous
rail. Regional materials use the most frequent non-river, non-ocean centerline biome.
Sandstone requires desert and red sandstone requires badlands. When multiple distinct
land biomes are sampled, an arid majority falls back to a non-sandstone palette for the
whole span. Catalog geometry alone never selects sandstone.
Each target chunk considers nearby centerlines in the immutable snapshot. Diagonal runs use
one major axis and outside corner blocks so adjacent rail sections meet at a face.

| Design ID | Source asset | Form |
| --- | --- | --- |
| `medieval_medium_arch` | `Medieval-Medium-Bridge-v1_1.12.schem` | mossy stone arch |
| `medieval_pier_gallery` | `Medieval-Pier-v1_1.21.schem` | spruce viaduct |
| `spruce_trestle` | `medieval-bridge.schem` | timber trestle |
| `spruce_beam` | `sprucebridge.schem` | timber beam |
| `mossy_stone_arch` | `bridge-1.schem` | mossy masonry arch |
| `double_stone_arch` | `bridge-2.schem` | double masonry arch |
| `stone_box_beam` | `bridge.schematic` | compact stone beam |
| `stone_viaduct` | `bridge2.schematic` | stone viaduct |
| `sandstone_beam` | `bridge3.schematic` | desert beam |
| `sandstone_culvert` | `bridge4.schematic` | low desert culvert |
| `red_rock_buttress` | `bridge5.schematic` | badlands buttress |
| `decorative_spruce_walk` | `decorative-brid-hdw078dp.litematic` | light timber walk |
| `medieval_covered_arch` | `medieval-bridge-c179p69k.litematic` | covered masonry arch |
| `puente_long_arch` | `puente-super-me-zyu6w4gn.litematic` | long double arch |
| `simple_spruce_span` | `simple-bridge-3q1vqz4d.litematic` | simple timber span |
| `fantasy_roofed_viaduct` | `fantasy-bridge.zip/Fantasy Bridge.litematic` | roofed fantasy viaduct |
| `old_ruined_arch` | `old-bridge.zip/Old_bridge.schem` | ruined masonry arch |
| `stonebridge_arch` | `stonebridge.zip/stonebridge.litematic` | dressed-stone arch |
| `bedrock_spruce_footbridge` | `decorative-spru-0ykozsjo.mcstructure` | spruce footbridge |
| `bedrock_stone_trestle` | `stonel-bridge-ercejax1.mcstructure` | stone trestle |
| `watchtower_arcade` | Fortified river bridge | Pointed arches and windowed towers at selected piers |
| `great_river_arch` | Unequal river spans | Wide central opening flanked by smaller bank arches |
| `triumphal_crossing` | Roman stone crossing | Central pier with a stepped gateway |
| `cloister_arch` | Weathered medieval bridge | Short rounded bays with weathered haunches and openings |
| `ravine_gallery` | Open-spandrel viaduct | Deep arch band with spaced uprights below the deck |

The binary reference files are kept outside the runtime jar. They are design references; the mod
places modular, repeatable geometry rather than cloning a fixed-size structure and stretching it.
