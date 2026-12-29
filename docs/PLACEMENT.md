# Milestone 3: placement report

Date: 2026-12-29. Paper 26.3 build 278. New chunks now contain real roads.

## Generated land seen from above

These images are drawn from the blocks in real generated chunks, not from the plan.

**Seed 1234, 384 x 384 blocks**
![Generated roads for seed 1234](maps/real1.png)

**Seed 987654321, 256 x 256 blocks**
![Generated roads for seed 987654321](maps/real3.png)

## What is built now

- A lane about 3 blocks wide with slightly ragged edges: 70% dirt path, 20% coarse dirt, 10% gravel.
- The road follows the real surface, block by block.
- Trees standing on the road are removed whole. Plants and overhanging leaves are cleared up to 4 blocks high.
- Nothing is built yet at fords, ferries and pits. Nothing will be built on ice or in jungle and swamp.

## Checks

The same land was generated three times for each of three seeds: without roads, with roads, and with roads but with the chunks requested in reverse order.

| Check | Result |
|---|---|
| Middle of the road paved | 932 of 939 blocks. Of the rest, 3 are the first block of a road, inside the village's own street, and 4 are in a pit |
| Roads different in reverse order | 0 blocks |
| Road blocks inside a village building or street | 0 |
| Road blocks in jungle or swamp | 0 |
| Plants or leaves left in the headroom | 0 |
| Water removed by accident | 0 |

## Speed

| Case | Without roads | With roads |
|---|---|---|
| 576 chunks, nothing planned beforehand | 15.1 s | 19.9 s; 15.7 s in reverse order |
| Creating a world, first chunks | 1.7 s | 2.2 to 2.5 s |

Repeated runs vary by a few seconds, so treat these as rough. Three changes were needed to get here:

1. Routes are searched on a 48-block grid first and in detail only near that result. This more than halved the height lookups.
2. Heights are computed only for the slice of the column where the surface usually is.
3. Chunks wait only for roads that can really touch them. Everything within 256 blocks is planned ahead in the background.

## How to try it

1. Run `./gradlew assemble` and copy `build/libs/village-roads-0.1.0-SNAPSHOT.jar` to the `plugins` folder of a Paper 26.3 server.
2. Start with a **new world**. If it is not called `world`, start once, add its name to `plugins/VillageRoads/config.yml`, and create the world again.
3. Use `/roads map` to find roads near you.

## Left for later milestones

- Slopes, cuts, fills, decks over pits and materials per biome (milestone 4). Until then roads can be bumpy.
- Fords and docks (milestone 5). Until then roads stop at the water.
- Saving the settings with the world, and limiting memory use on long explorations (milestone 6). Until then, updating the plugin can shift roads at the edge of explored land.
