# Minebahn: specification

Status: agreed on 2026-12-29. Values marked *proposed* are starting points to tune. References such as (D4) point to [DECISIONS.md](DECISIONS.md).

## Goal

Villages are joined by roads that are part of world generation, like any other structure. The roads follow the landscape and look as if vanilla Minecraft made them. Players need no client mod.

## Scope of v1

Included:
- Overworld villages, including those added by datapacks
- Roads with materials by biome, gentle slopes, small cuts and fills (D7, D8)
- Fords at short water crossings and ferry docks at long ones (D11)
- Docks for villages near the ocean (D12)
- Markers across water, ice, jungle and swamp, where there is no road (D22)
- A config file and a few admin commands

Not included:
- Bridges, by design (D11)
- Changes to existing chunks, by design (D6)
- Tunnels, signposts, lamps along roads, gameplay effects (D7, D10)
- Working ferries that move players
- Nether, End, Folia, and Paper versions other than 26.3

## Requirements

1. **Deterministic.** The same seed, datapacks and settings give the same roads, whatever order chunks generate in and whether or not a cache exists. Each world keeps its own copy of the settings (D9).
2. **No seams.** A road continues exactly across chunk borders.
3. **Villages stay intact.** Roads never cut through buildings; roads join a village at a street end, or at its edge if that cannot be predicted (D16).
4. **Other structures stay intact.** Routes avoid them where they can be predicted.
5. **Usable.** On land and through fords, a player can walk or ride without jumping. The only gaps are ferry crossings and excluded biomes.
6. **Excluded biomes stay wild.** In jungle and swamp the plugin only places small markers (D13, D22).
7. **Vanilla level of detail.** Compare against village streets and small vanilla structures (D8).
8. **Off the main thread.** No noticeable tick lag. The acceptable slowdown of chunk generation is set after the first benchmark.
9. **Fails safely.** If planning fails, the chunk generates without the road and the problem is logged.
10. **Sparse network.** At most three links per village, apart from the exception in D14, and no crossings (D15).
11. **Follows the server.** Village spacing is read from the server, not hard-coded. No roads if structures are turned off.

## How it works

1. **Find villages.** The game divides the world into cells (34 x 34 chunks by default) with at most one village candidate each. For the cells near a chunk, get the candidate position and check whether a village really generates there. The full village layout is only computed for villages that get a road.
2. **Choose links.** Apply the neighbour rule (D4), drop links over the maximum length (D5), then limit each village to three links (D14). Links over 2000 blocks pass through failed village candidates as waypoints, which splits them into separately planned pieces (D17).
3. **Plan the route.** Run an A* search on a grid of 48 blocks, then in detail on 16 blocks near that result, then on 8 blocks to avoid small peaks (D20), using predicted ground height and biome. Slope, water, excluded biomes and closeness to structures cost extra. The search stays on the land owned by its link, so roads never cross (D15), and within a maximum distance of the straight line, so a chunk knows which links could reach it.
4. **Add village docks.** For a village near the ocean, plan a short road to the best nearby shore point (D12). It joins a village road rather than crossing it.
5. **Divide the route into sections** (see below).
6. **Shape the road.** Smooth the line, cut narrow peaks (D20), then choose its height in steps of half a block (D19). The height starts and ends at the village street, and a side road starts at the height of the road it leaves. Near a village, the prediction includes how the game reshapes the land around houses.
7. **Place blocks.** For each new chunk, look up the sections crossing it and place only the blocks inside that chunk. The height always comes from the plan, so chunks fit together; the real blocks only decide how much to dig, fill or deck over.

Links are always planned from the same end, so the result does not depend on which village was found first. Routes near players are planned ahead; if a chunk needs one that is not ready, its generation thread waits for it.

### Section types

| Section | Where | What is built |
|---|---|---|
| Road | Land | Surface, foundation, cleared headroom, slabs or stairs on slopes |
| Ford | Water up to 48 blocks wide | Bed raised to leave one block of water; gently sloped banks (D21) |
| Ferry | Wider water | A dock at each end, beacons in between (D22) |
| Ice | Water that freezes over (D18) | Beacons on wide crossings (D22) |
| Gap | Jungle or swamp | Pillars or lantern posts (D22) |

The excluded-biome rule wins over the others: a ford or dock that would fall in jungle or swamp is not built. Landing places outside those biomes are preferred.

### Docks

- A small wooden pier: slabs on log posts, reaching just far enough to launch a boat (D21)
- Wood type follows the biome; three simple shapes chosen by position
- Sits just above water level and connects to the road without a jump
- The same design serves ferry crossings and ocean villages

## Components

| Component | Responsibility |
|---|---|
| `TerrainOracle` | The only code using server internals: village positions, ground height, biome |
| `NetworkPlanner` | Which villages are linked, which get an ocean dock, and the route of every road. Uses `RouteSearch` and `Shaper` |
| `RoadIndex` | Finds the roads at a chunk and plans the surroundings ahead |
| `WorldSettings` | The copy of the generation settings kept with each world (D9) |
| `RouteCache` | Memory and disk cache of planned routes; safe to delete (D9) |
| `RoadPopulator` | Places blocks in new chunks; must be thread safe |
| `Commands` | Admin commands |

Everything that plans uses no Minecraft classes, so they can be unit tested and drawn as map images without a server.

## Draft configuration

The material mixes are *proposed*; the other values are agreed defaults. A world uses the values from its first start; later edits only affect new worlds.

```yaml
worlds: [world]
network:
  max-link-length: 4000      # blocks, straight line
  waypoints-above: 2000      # longer links pass through failed candidates (D17)
  max-links-per-village: 3
  excluded-biomes:
    - minecraft:jungle
    - minecraft:sparse_jungle
    - minecraft:bamboo_jungle
    - minecraft:swamp
    - minecraft:mangrove_swamp
water:
  max-ford-width: 48         # wider crossings get ferry docks
  max-ferry-length: 2000     # no road if a crossing is wider
  village-dock-distance: 128 # from village edge to ocean shore
markers:                     # distance in blocks (D22)
  water: 192                 # halved among icebergs
  open: 48                   # swamp, sparse jungle
  dense: 16                  # jungle, bamboo jungle, mangrove swamp
road:
  width: 3
  materials:                 # biome group -> weighted blocks
    default:  { dirt_path: 7, coarse_dirt: 2, gravel: 1 }   # also taiga and savanna
    sand:     { smooth_sandstone: 7, sandstone: 2, cut_sandstone: 1 }
    badlands: { smooth_red_sandstone: 7, red_sandstone: 2, cut_red_sandstone: 1 }
    snowy:    { gravel: 7, packed_mud: 2, cobblestone: 1 }
    rocky:    { gravel: 7, cobblestone: 2, stone: 1 }
```

## Draft commands

| Command | Purpose |
|---|---|
| `/roads info` | Villages and links near you |
| `/roads map [radius]` | Export the planned network as an image |
| `/roads stats` | Planning times and cache use |

## Feasibility

The main risks were tested in milestone 1 and the approach works. Results, measurements and open points are in [FEASIBILITY.md](FEASIBILITY.md).

## Milestones

1. **Feasibility:** done on 2026-12-29.
2. **Planning:** done on 2026-12-29. Maps and results are in [PLANNING.md](PLANNING.md).
3. **Basic roads:** done on 2026-12-29. Images and checks are in [PLACEMENT.md](PLACEMENT.md).
4. **Good roads:** done on 2026-12-29. Pictures and checks are in [ROADS.md](ROADS.md).
5. **Water:** done on 2026-12-29. Pictures and checks are in [WATER.md](WATER.md). Markers were added after it, see [MARKERS.md](MARKERS.md).
6. **Release:** cache, per-world settings, config, commands, performance check with pregeneration.
