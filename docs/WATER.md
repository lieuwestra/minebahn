# Milestone 5: water report

Date: 2026-12-29. Paper 26.3 build 278. Roads now cross small water on fords, end at docks on wide water, and villages near the ocean have a dock of their own. The choices behind this are in [D21](DECISIONS.md#d21-shape-of-fords-and-docks), which the owner accepted after seeing them in the game.

## Pictures

Drawn from the blocks in real generated chunks. Trees are left out, and shallow water is drawn see-through.

**Ford of 40 blocks, seed 1234**
![Road through shallow water](maps/m5-ford.png)

**Dock of a village at the ocean, seed 1234**
![Pier at the end of a road](maps/m5-village-dock.png)

**Ferry crossing with a dock directly at a village street, seed -77001**
![Two docks facing each other](maps/m5-street-dock.png)

## Checks on generated land

25 areas on three seeds, each generated without roads, with roads, and with roads in reverse chunk order.

| Check | Result |
|---|---|
| Places where a player must jump or cannot pass | 0 on about 3000 blocks, fords included |
| Depth of 11 fords, 356 blocks along the middle | One block, apart from the steps at the edges |
| Water that would flow out beside a ford or dock | 0 |
| 13 docks: posts on the bottom, open water in front | All |
| 13 docks: deck reachable on foot | 10 from the road. 2 lie at a village street, half a block higher or lower. 1 has too little road for the test; a picture showed that it is joined |
| Road blocks different in reverse order | 0 |
| Village blocks changed, blocks in jungle or swamp | 0 |

## Checks on the maps

Three maps of 5000 x 5000 blocks:

| | Result |
|---|---|
| Ferry landings with a dock | 78 of 82; the other 4 are in jungle or swamp |
| Villages near the ocean | 12 have their own dock and 3 share one with a ferry. 7 have none, because no shore is in reach or the village lies too high above it |
| Fords at the planned depth | 1168 of 1169 points; at one, the land is too steep and the road stays higher |

## Speed

576 chunks took 9.4 s without roads and 11.6 s with roads, on a fairly quiet computer. The extra 2.2 s was 2.8 s in milestone 4.

## Known limits

- A dock is not built where a street or cliff right at the water is too high for the road to come down.
- In cold places, the game may later freeze the water of a ford. The ice is level with the road, so it can still be crossed.
