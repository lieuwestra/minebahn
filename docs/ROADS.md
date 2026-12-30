# Milestone 4: road quality report

Date: 2026-12-29. Paper 26.3 build 278. Roads now have proper slopes, materials per biome and clean joins with villages.

## Pictures

Drawn from the blocks in real generated chunks. Trees are left out of the slanted views, because they would hide the road.

**Hillside with a plank deck over a cave opening, seed -77001**
![Road along a hillside](maps/m4-steep.png)

**Rough land near a snowy village, seed 1234.** The staircase at the top right is the kind of place that still looks odd.
![Road with stairs](maps/m4-snowy.png)

**Desert, seed 1234**
![Sandstone road in a desert](maps/m4-desert.png)

**Village with three roads and a fork, seen from above, seed 1234**
![Village with roads](maps/m4-village.png)

## What changed

- **Slopes:** heights go in steps of half a block, with slabs on gentle slopes and stairs on steep ones. One-block bumps are ignored.
- **Land beside the road** slopes up or down to meet it.
- **Holes** up to 6 blocks deep are filled; deeper ones get a plank deck.
- **Materials** follow the biome, with a few blocks of mixing at the border.
- **Village joins:** the game reshapes the land around houses. The height prediction now includes that, so it is exact in 98.5% of places around villages instead of 92.4%.
- **Forks:** a side road starts at the height of the road it leaves.

The choices behind this are in [D19](DECISIONS.md).

## Checks

Eight areas of 192 x 192 blocks on three seeds: three village centres, snowy, desert, savanna, a steep hillside, and the edge of an excluded biome. Each was generated without roads, with roads, and with roads in reverse chunk order.

| Check | Result |
|---|---|
| Middle of the road at the planned height | All 1128 blocks outside the villages |
| Places where a player must jump or cannot pass | 0 on 1129 blocks |
| Joins with a village street | 9 joins: 8 level with the street, 1 a block higher |
| Road blocks different in reverse order | 0 |
| Ground beside the road different in reverse order | 7 columns, where vanilla placed a tree or snow differently |
| Village building or street blocks changed | 0 |
| Blocks changed in jungle or swamp | 0 |
| Trees left hanging over dug-away ground | 0 |
| Ponds cut open | 0 |
| Water columns filled | 28, at shores and small ponds in the way |

The walk test follows the real blocks and allows steps of 0.6 blocks, the most a player takes without jumping.

Two network maps of 3000 x 3000 blocks (36 roads) show how much the land is changed: 98% of road points stay within 3 blocks of the natural ground, and 13 to 15% of the road is slabs. Fewer than 1% of the points need a cut or fill of more than 6 blocks.

## Speed

576 chunks took 14.7 s without roads and 17.5 s with roads. The extra time was 4.8 s in milestone 3 and is 2.8 s now. This larger area around the first village also passed every check above. The computer was busy with other work, so treat this as rough.

## After the first visit

The first walk through the game led to [D20](DECISIONS.md#d20-village-exits-humps-and-decks). The same three maps of 5000 x 5000 blocks before and after:

| | Before | After |
|---|---|---|
| Roads leaving a village within 10 degrees of the street | 102 of 204 | 186 of 204 |
| Roads leaving at more than 20 degrees | 61 | 12 |
| Humps of 3 blocks or more, up and down again within 64 blocks | 288 | 88 |
| Humps of 5 blocks or more | 91 | 11 |
| Up and down per km of road | 132 to 148 blocks | 93 to 111 blocks |
| Steepest long climb | 44 blocks up in 64 | 43 blocks up in 64 |
| Total length of road on land | 82.1 km | 84.0 km |
| Time to plan all three maps | 54 s | 69 s |

- Of the 12 sharp turns, 6 face a hill or drop of 9 to 37 blocks. Most of the others are at village edges where the road has too little land of its own to go straight.
- Roads now avoid deep holes more often, so plank decks are rarer: 40 planned points more than 6 blocks above the land, against 73 before.
- Eleven areas of generated land, 1435 blocks of road: no place where a player must jump, no road blocks different in reverse order, no steep planks, and every street joined within one block of its height.
- A new world starts as fast as before.

`tools/measure.sh` repeats the map measurements and `tools/play-server.sh` starts a server with a menu of examples.

## Known limits

- At cliffs, the road can climb on a high staircase. This is rare.
- Roads stopped at the water in this milestone. Fords and docks are in [WATER.md](WATER.md).
- Vanilla itself places a few trees and some snow differently depending on the order in which chunks generate. The ground right under such a tree can differ; the road does not.
