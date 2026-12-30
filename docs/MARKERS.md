# Markers where no road is built

Date: 2026-12-30. Paper 26.3 build 278. Routes across water, ice, jungle and swamp now have markers, so players can find the other side. The choices behind this are in [D22](DECISIONS.md#d22-markers-where-no-road-is-built).

## Designs

![Four markers](maps/markers.png)

From left to right: a pillar in a jungle, a lantern post in a mangrove swamp, a beacon in a warm ocean and a beacon in a frozen ocean. The pictures are drawn from blocks in real generated chunks, without trees.

## At the end of a road

![Three markers at the end of a road](maps/markers-road-end.png)

Every stretch without a road has a marker directly at both ends of the road. From left to right: a post where a road stops at a swamp, a beacon beside a ferry dock, and one that floats beside the pier of a village, because the houses leave no room on the shore.

| Check | Result |
|---|---|
| Distance from the end of the road to its marker, 84 road ends on 2 maps of 8000 x 8000 blocks | Usually 4 blocks, 95% within 7, at most 7.4 |
| Marker in sight while walking the last 24 blocks of the road, 12 road ends in generated land | 11 of 12; at one swamp, trees hide it until the end |
| Markers on a road, on a pier or against a house | 0 |
| Water in front of the pier free for boats, 6 docks | All |

## Can players see the next one?

A test followed the line of sight through the generated blocks, from every marker to the next and back. "Close by" means a player may step up to 4 blocks sideways or 6 blocks ahead.

| Land | Distance | Next marker in sight |
|---|---|---|
| Jungle, 2 areas | 16 blocks | 4 of 20 at once, 16 of 20 from close by |
| Mangrove swamp | 15 blocks | 3 of 10 at once, 9 of 10 from close by |
| Sparse jungle | 39 blocks | 2 of 2 |
| Swamp | 44 blocks | 2 of 2 |
| Frozen ocean, 3 areas | 84 to 89 blocks | 8 of 8 |

- At first, jungle markers stood 32 blocks apart. The next one could then hardly ever be seen, so the distance was halved.
- At first, beacons in the frozen ocean stood 185 blocks apart, and icebergs hid the next one.
- In open ocean the view depends on the render distance of the player. The land in between was checked on the maps, but nobody has judged a beacon at 190 blocks in the game yet.

## Other checks

| Check | Result |
|---|---|
| Planned markers that were built | All |
| Markers in another place when chunks generate in reverse order | 0 |
| Marker blocks different in reverse order | At most a stair at the foot of a pillar, where vanilla placed a tree differently |
| Furthest distance between two stops on open water, on 3 maps | 186 blocks |
| Jungle or swamp changed away from markers | Only what vanilla itself changes when the chunk order differs |
| Roads, fords and docks | Unchanged |
| Time to generate 576 chunks | 11.7 s with the plugin and 9.2 s without; it was 11.6 s and 9.4 s before the markers |

## Snow and moss

- **Snow in the air:** Minecraft lays snow on leaves. When a road removed a tree, that snow stayed behind. It now lands on the ground below. Three areas in snowy taiga had 221, 293 and 249 pieces of snow in the air; now there are 0.
- **Grass beside snowy roads** sometimes looked snowy without snow on it. That was 10 to 39 blocks per area, and is now 0.
- **Pale gardens:** vanilla moss could grow over the dirt in a road, depending on the order of chunks. Roads there now use blocks that moss leaves alone.

## Known limits

- Vanilla adds icebergs across chunk borders. One could still cover a beacon in a frozen ocean; it did not happen in the 7 beacons checked.
- Where the route crosses a cave opening or ravine wider than about 24 blocks, a marker can be left out.
