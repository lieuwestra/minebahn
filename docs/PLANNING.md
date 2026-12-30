# Milestone 2: planning report

Date: 2026-12-29. Paper 26.3 build 278. The planner works out the whole network; no blocks are placed yet.

## Maps

Each map covers 6000 x 6000 blocks around 0 0.

| Mark | Meaning |
|---|---|
| Red shapes in a circle | Village, with its real building layout |
| Brown line | Road |
| Thick light blue line | Ford |
| White dashes | Ferry crossing; nothing is built |
| Pink dashes | Gap in jungle or swamp; nothing is built |
| Yellow dot | Ferry dock |
| Orange dot | Dock of a village near the ocean |

Bright green is jungle, dark olive green is swamp.

**Seed 1234**
![Road network for seed 1234](maps/seed1.png)

**Seed -77001**
![Road network for seed -77001](maps/seed2.png)

**Seed 987654321**
![Road network for seed 987654321](maps/seed3.png)

To draw another area, use `/roads map [radius]` in the game (around you) or the console (around 0 0). The image is saved in `plugins/Minebahn/maps`.

## Results over the three maps

| Check | Result |
|---|---|
| Roads planned | 173, including docks for villages near the ocean; every link in view got a road |
| Roads crossing each other | 0 |
| Roads through village buildings or streets | 1 point out of about 31,000 grazes a village piece |
| Same map from two separate server runs | Identical |
| Road starts at a street end | All but 15, which fork from another road of the same village |
| Height difference between road and land | Usually none; 90% of points within half a block, 99% within 4 blocks |

## Water crossings

| Width in blocks | Number | Built as |
|---|---|---|
| Up to 24 | 274 | Ford |
| 25 to 48 | 72 | Ferry |
| Over 48 | 55 | Ferry |

More than half of the ferries are river crossings of 25 to 48 blocks, where two docks face each other at close range. Afterwards the ford limit was raised to 48 (D11), so those become fords. The maps above still show the old limit.

## Details decided while building

These follow from earlier decisions and can be changed.

- **Short pieces.** Less than 24 blocks of road between two jungle or swamp gaps is dropped. Less than 24 blocks of land between two ferry crossings gets no docks.
- **Slopes.** At most half a block per block, so slabs are enough. Where that would need a cut or fill deeper than 4 blocks, the road may be as steep as stairs.
- **Pits.** The road passes over narrow holes such as cave openings instead of dipping into them. Some are very deep, so placement needs a small deck there, not a full fill.
- **Forks (D16).** Two roads share a street end only when one of them has no usable street end on its own land.
- **Waypoints (D17).** If the pieces between waypoints cannot be connected, the link is planned directly.
- **Other structures.** Roads keep 5 blocks away from surface structures such as temples and outposts.

## Known limits

- Some villages near the ocean get no dock because no shore can be reached within 128 blocks: 7 cases on these maps, against 27 that got one.
- Only three long links appeared on these maps: two used waypoints, one was planned directly.
- On the maps above, frozen rivers and oceans are still treated as open water. Roads now stop at the ice (D18).
- Plans were kept in memory only and never cleared. Since milestone 6 there is a limit, and routes are stored on disk.
