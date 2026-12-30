# Decisions

Each entry gives the decision, its status, and the options that were weighed.
**Accepted** means confirmed by the project owner. **Proposed** means still open to confirmation. Dates: D1 to D21 are from 2026-12-29, D22 to D25 from 2026-12-30.
When a decision changes later, keep the old entry, mark it *Superseded*, and link the new one.

| # | Question | Decision | Status |
|---|----------|----------|--------|
| D1 | Minecraft/Paper version | 26.3 only for now, latest dependencies, no backwards compatibility | Accepted |
| D2 | Public API or server internals | Internals, isolated in one module | Accepted |
| D3 | When road blocks are placed | During chunk generation, like any structure | Accepted |
| D4 | Which villages are linked | Relative neighbourhood graph | Accepted; refined by D14 |
| D5 | Far-apart villages | Maximum link length; villages out of range stay unconnected | Accepted; limit raised to 4000 by D17 |
| D6 | Existing chunks | Never changed | Accepted |
| D7 | Slopes and terrain | Follow the land, small cuts and fills; no bridges; tunnels later | Accepted |
| D8 | Appearance | 3 wide, materials by biome, vanilla level of detail | Accepted |
| D9 | Determinism and storage | Roads depend only on seed and generation settings; route storage is only a cache; each world keeps a copy of its settings | Accepted |
| D10 | Extras in v1 | Docks, and markers where no road is built (D22); signposts and lamps along roads later | Accepted |
| D11 | Water crossings | Up to 48 blocks wide: shallow ford. Wider: ferry dock on each side | Accepted |
| D12 | Villages near the ocean | Within 128 blocks: road to a small dock on the shore | Accepted |
| D13 | Jungle and swamp | No road there; roads stop at the edge and resume on the other side, with markers in between (D22) | Accepted |
| D14 | Links per village | Up to three; a fourth only where dropping it would cut off villages or force a very long detour | Accepted |
| D15 | Crossing roads | Never; each road stays on the land closest to its own link | Accepted |
| D16 | Where roads join a village | At a street end facing the other village; roads that share one fork outside | Accepted |
| D17 | Isolated villages and groups | Longer links across empty land, guided by failed village candidates | Accepted |
| D18 | Frozen water | The road stops at the ice and resumes on the other side | Accepted |
| D19 | Slopes and land beside the road | Slabs and stairs so nobody has to jump; sloped banks; plank decks over deep holes | Accepted, with the changes in D20 |
| D20 | Village exits, humps and decks | Straight out of the street; no needless ups and downs; decks only where nearly level | Accepted |
| D21 | Shape of fords and docks | Fords one block deep on a gravel bed; docks are small slab piers at right angles | Accepted |
| D22 | Markers where no road is built | Signal fires on water and ice, stone pillars in jungle, lantern posts in swamp; the first and last directly at the end of the road | Accepted |
| D23 | Settings, stored routes and memory | Both kept in the world's own folder; stored routes recognise changes themselves; memory use has a limit | Accepted |
| D24 | Licence | MIT | Accepted |
| D25 | Downloads | Releases and a Maven package on GitHub, made by a workflow when a version tag is pushed | Accepted; the way it works is Proposed |

## D1: Target version

**Decision:** 26.3 is the only supported Paper version for now. Use the latest version of every dependency. Never add code for older versions.

The first decision was "26.3 and newer". The feasibility test showed that 26.4.1 changed internals we use, so one jar cannot run on both (see [FEASIBILITY.md](FEASIBILITY.md)). Moving to a newer version later takes only a small change, and then replaces 26.3.

Versions on 2026-12-29:

| Dependency | Version | Note |
|---|---|---|
| Paper 26.3 | build 278 | Stable; build target |
| Java | 25 | Minimum for Paper 26.3 |
| Gradle | 9.9.4 | |
| paperweight-userdev | 2.0.0-beta.24 | Beta, but the line Paper's own example plugin uses |
| run-paper | 3.2.0 | Starts a test server from Gradle |
| JUnit | 6.1.3 | |

## D2: Public API or server internals

The planner must know where villages are and how high the ground is in land that *has not been generated yet*.

| Option | For | Against |
|---|---|---|
| A. Public API only | Survives updates better | Village lookup returns one result at a time and can freeze the server. We found no general way to get the ground height of ungenerated land in a normal vanilla world. |
| **B. Internals through `paperweight-userdev`** | Can ask the game's own generator both questions | Not supported or guaranteed by Paper; expect some work per Minecraft version |
| C. Reimplement village placement and terrain noise | No dependency on internals | Large, and wrong as soon as a datapack changes generation |

**Decision: B**, with all internals behind one small interface (`TerrainOracle`).

## D3: When road blocks are placed

| Option | For | Against |
|---|---|---|
| **A. During chunk generation** | Part of the world from the start; off the main thread; works with pregeneration tools | Planning must be fast or done ahead |
| B. After the chunk loads | Simpler | Roads pop in; main thread cost; may overwrite player changes |
| C. Admin command on a pregenerated area | Simplest | Not world generation |

**Decision: A.** Roads behave like any other structure. If the world is created with structures turned off, there are no roads.

A road cannot literally be one vanilla structure, because it can be far longer than the area a structure may cover. The plugin therefore adds its own step to chunk generation.

## D4: Which villages are linked

The world is practically endless, so each chunk must be able to work out its own roads from nearby villages alone.

| Option | Result | Everything connected? | Decided locally? |
|---|---|---|---|
| A. Nearest N villages | Clusters, sometimes parallel roads | Not guaranteed | Yes |
| B. Minimum spanning tree | Fewest roads, long detours | Yes | No |
| **C. Relative neighbourhood graph** | Natural sparse network with some loops | Yes, until a length limit applies | Yes |
| D. Delaunay triangulation | Dense web | Yes, until a length limit applies | Harder |

**Decision: C.** Two villages are linked unless a third village is closer to both of them than they are to each other. D14 adds a limit per village.

## D5: Far-apart villages

**Decision:** links are at most about 2000 blocks long (configurable). *Superseded by D17: the limit is now 4000, and 2000 applies to a single ferry crossing.* Villages without a neighbour in range stay unconnected.

**Consequence of D11:** a link within this limit may cross water by ferry. Nearby landmasses can therefore be joined by a pair of docks, while distant ones keep separate networks.

## D6: Existing chunks

**Decision:** roads appear only in newly generated chunks. If the plugin is added to an existing world, roads start at the edge of explored land. There will be no command to add roads to old chunks.

## D7: Slopes and terrain

| Option | Result |
|---|---|
| A. Only replace the surface block | Cheap, but bumpy and hard to ride |
| **B. Gentle routes, smoothed slopes, small cuts and fills** | Looks intentional |
| C. As B, plus tunnels | Much more work; possible later |

**Decision: B.** The bridges in the original recommendation were rejected. Water is handled by D11.

## D8: Appearance

**Decision:** 3 blocks wide, slightly irregular edges, with a material mix per biome group.

**The level of detail should roughly match vanilla.** Village streets and small vanilla structures are the reference: simple shapes, common blocks, a few variants, light randomness. No dense decoration. The same applies to docks.

## D9: Determinism and storage

**Decision:** roads are a pure function of the world seed and the generation settings, including datapacks. Planned routes may be stored on disk to save time, but deleting that cache must never change the result.

Each world keeps a copy of its generation settings, taken on first use, so that editing the config does not break roads that are half explored. This copy is not part of the cache and must not be deleted with it. A plugin update that changes the planning algorithm can still cause mismatches at the edge of explored land, as a Minecraft terrain update does.

## D10: Extras in v1

**Decision:** docks (D11, D12) are the only additions beyond the road itself. *D22 adds markers where there is no road.* Signposts and lamps are the first candidates for v2. Other ideas: tunnels, faster movement on roads, no monster spawning on roads, roads to other structures.

## D11: Water crossings

**Decision:** no bridges.

| Crossing | Treatment |
|---|---|
| Up to 48 blocks wide | **Ford:** the bed is raised so the water is shallow enough to walk through |
| Wider | **Ferry:** a small dock at both ends; only markers in between (D22) |

Fords keep one block of water, so players can wade and the river still looks continuous. The width limit is configurable. It was first set to 24 blocks and raised to 48 after milestone 2, because 72 of 127 ferry crossings on three test maps were rivers of 25 to 48 blocks. See [PLANNING.md](PLANNING.md).

The docks are scenery and landing places; players bring their own boat. The plugin does not move players.

## D12: Villages near the ocean

**Decision:** a village close to an ocean biome gets a road to a small dock on the shoreline, even when no link needs one. If a ferry link leaves from the same shore, both share one dock.

"Close" means a reachable ocean shore within 128 blocks of the village edge (configurable).

## D13: Jungle and swamp

**Decision:** roads, fords and docks are never built in jungle or swamp biomes. A road that has to pass through stops at the biome edge and resumes where it leaves the biome. The part in between is still planned, so both ends line up, but no road is built there. *D22 adds markers.*

- Default list: `jungle`, `sparse_jungle`, `bamboo_jungle`, `swamp`, `mangrove_swamp`. Configurable.
- The route search prefers a reasonable detour over a gap.
- Vanilla villages do not generate in these biomes. If a datapack adds one, it still counts for links, and its roads begin at the biome edge.

## D14: Links per village

**Decision:** the network is a graph with villages as nodes, and each village links to up to three others.

The options were simulated on random maps with vanilla village spacing and the 2000-block limit: three kinds of map, five of each, about 1300 to 2200 villages per map. Ranges cover the averages of the three kinds. Terrain was not simulated.

| Rule | Average links | Villages with more than 3 | Crossings per map | Extra separate networks per map |
|---|---|---|---|---|
| Link everything in range | 14 to 24 | nearly all | tens of thousands or more | 0 |
| Each village picks its 3 nearest | 3.6 | 47 to 49% | 87 to 107 | 0.4 to 7 |
| Only when both pick each other | 2.4 | 0 | 7 to 11 | 79 to 90 |
| D4 without a limit | 2.5 to 2.7 | 6 to 9% | 0 | 0 |
| D4, strictly 3 | 2.4 to 2.5 | 0 | 0 | 0.6 to 4 |
| **D4, 3 with exception** | 2.4 to 2.6 | 2 to 3% | 0 | 0 |

"Extra" means splits caused by the rule, not by villages being out of range.

**Chosen rule:** the last row. Start from the D4 links. A village with more than three gives up links beyond its three shortest, but only if a detour of at most ten shorter links still joins the two villages. If there is no such detour, the fourth link stays. This never splits a network.

A road to an ocean dock (D12) does not count as a link.

## D15: Crossing roads

**Decision:** roads between villages never cross.

D4 links never cross when drawn as straight lines. Real roads bend around terrain, so they could still meet.

**Method:** each link owns the land that is closer to its straight line than to any other link's line, and its road must stay on that land. Two roads then cannot cross, and no road has to know the route of another. The cost is less room for detours, especially close to a village, so some roads will be steeper or need a ferry. The feasibility test must show that routes still look natural; if not, revisit this method.

A road to an ocean dock is planned after the links. If it reaches a village road, it joins it as a side road instead of crossing.

## D16: Where roads join a village

**Decision:** a road connects to the end of an existing village street, on the side facing the other village, so it continues the street. If street ends cannot be predicted, the road stops at the village edge.

Each road gets its own street end where possible. If two roads must share one, they start as a single road and fork just outside the village. This is a small exception to the "own land" method in D15; the roads still do not cross.

## D17: Isolated villages and groups

**Problem:** where many village candidates in a row fail (unsuitable biome), villages can be out of range of each other. The idea was to treat failed candidates as nodes too.

Simulated on random maps with patchy biomes, four maps per column. Real biome maps will differ, so read these as a comparison, not a forecast. Percentages are the share of villages in the largest connected network; the number after it is blocks of road per village.

| Rule | 35% of cells have a village | 25% | 15% |
|---|---|---|---|
| Links up to 2000 (current, D5) | 62%, 715 | 47%, 711 | 37%, 707 |
| Links up to 3000 | 97%, 751 | 82%, 722 | 38%, 710 |
| **Links up to 4000** | 100%, 781 | 95%, 745 | 38%, 711 |
| Links up to 6000 | 100%, 791 | 99.8%, 791 | 60%, 739 |
| All candidates as nodes | 100%, 2142 | 100%, 2992 | 100%, 5013 |
| Same, dead ends removed | 100%, 2136 | 100%, 2984 | 100%, 4999 |

- Single isolated villages were rare (under 0.1%). Separate *groups* of villages are the real issue.
- Candidates as nodes connect everything, but need 3 to 7 times as much road. Removing dead ends hardly helps, because the extra roads form loops rather than dead ends.
- A longer limit adds little road. Under D4 a long link exists only when no village lies closer to both ends, so it can only appear across a real gap. Every link that exists today stays the same.

**Decision:**
1. Only real villages are nodes. The maximum link length is 4000 blocks instead of 2000 (changes D5).
2. A link over 2000 blocks is routed through failed candidates on its own land. These waypoints give the road natural bends and split it into shorter pieces that can be planned separately. Candidates in water, jungle or swamp are skipped. A candidate that no link needs gets no road.
3. A single ferry crossing stays limited to 2000 blocks, so distant landmasses remain separate as agreed in D5.

**Cost:** each chunk must consider villages up to twice as far away, about four times as many cells. Results are cached; the feasibility test measures the effect.

## D18: Frozen water

**Decision:** where a river or ocean freezes over during generation, the road stops at the ice and resumes on the other side. No ford and no docks, because players can walk across. *A wide crossing gets markers (D22).* A village on a frozen ocean shore gets no dock.

A crossing counts as frozen when at least 90% of it has ice. Otherwise D11 applies.

## D19: Slopes and land beside the road

**Decision:** chosen while building milestone 4 and accepted after seeing it in the game, with the changes in D20.

- Heights go in steps of half a block. Gentle slopes use slabs, steep ones use stairs, so nobody has to jump.
- Bumps of one block over a few blocks are ignored, and flat stretches use whole blocks, so slabs stay rare.
- Land beside the road slopes up or down one block per block, over at most 6 blocks.
- Hills are dug away to the sky up to 12 blocks deep. Under anything higher only the headroom is cleared.
- Holes up to 6 blocks deep are filled. Over deeper ones, such as ravines and cave openings, the road becomes a plank deck. This is not a bridge over water, so it does not go against D11. *D20 limits this to nearly level road.*

## D20: Village exits, humps and decks

After walking the milestone 4 roads in the game on 2026-12-29, the owner asked for four things. The numbers are the way this was built. The owner accepted the result after a second visit.

| Wish | How it works |
|---|---|
| Roads should not leave a village street at an angle, unless going straight on means a steep hill | The road continues the street for up to 24 blocks and then curves. Land more than 8 blocks higher or lower within that distance counts as a hill, and the road may turn at once. The route search picks the street end, and prefers one that can be continued |
| No small peaks, and no steep climb followed by a steep descent, if a short detour avoids it | Every block up or down costs as much as 4 blocks of extra road. A last search on an 8-block grid finds detours around small peaks. Narrow peaks that remain are cut, by at most 4 blocks |
| Plank decks only on level or gently sloping road | A deck rises at most 1 block in 4 and has no stairs. Steep road high above the land stands on stone |
| Long steep climbs are fine | A steady climb costs the same along every route, so nothing pushes roads away from it |

The results are in [ROADS.md](ROADS.md#after-the-first-visit).

## D21: Shape of fords and docks

**Decision:** chosen while building milestone 5, within D8, D11, D12 and D13. The owner accepted it after seeing it in the game.

Fords:
- The bed lies one block below the water surface. Slabs or stairs at both sides mean nobody has to jump.
- The bed is gravel, cobblestone and some mossy cobblestone; sandstone in deserts. The ground beside it slopes down under water, so it looks like a natural shallow.
- Where a street or cliff is too close to the water for the road to come down in time, the road stays higher at that spot.

Docks:
- Three blocks wide, made of slabs half a block above the water, on log posts that stand on the bottom. The outer corners of the end stick out as moorings.
- Always at right angles to the world grid, like everything vanilla builds, even where the road arrives at an angle.
- As short as possible: at least three blocks over water, up to where the water is two blocks deep, and never more than 11 blocks from the end of the road.
- Three shapes, chosen by position: straight, a wider end, or an arm to one side.
- Wood follows the biome behind the shore: oak, spruce or acacia, the same as plank decks.
- No dock is built where the road cannot come down to the water, or where any part would be in jungle or swamp.

## D22: Markers where no road is built

**Decision (owner):** routes get markers where they have no road: in swamps, in jungles and on the ocean. Fewer are needed where the view is good; on the ocean one every 12 chunks, so that the next is in sight at the default render distance. The designs were left open; the owner accepted the ones below after seeing them in the game, with one change: the first and last marker must stand directly at the end of the road.

| Where | Marker | Distance |
|---|---|---|
| Ocean, and other wide water | **Beacon:** a signal fire in a basket on a post, 6 blocks high, on a raft chained to the bottom. Hay under the fire lets the smoke rise about 24 blocks, so it can be seen by day and by night | At most 192 blocks |
| Frozen ocean | The same beacon, on a raft, on the ice or on an iceberg | At most 96 blocks, because icebergs block the view |
| Jungle and bamboo jungle | **Pillar:** weathered stone in the blocks of a jungle temple, with a lantern on top | About 16 blocks |
| Sparse jungle | The same pillar | About 48 blocks |
| Swamp | **Post:** an oak post with a lantern on an arm that points along the route | About 48 blocks |
| Mangrove swamp | The same post in mangrove wood | About 16 blocks |

- Rafts are bamboo in warm water, spruce in cold water and oak elsewhere.
- The 16 blocks come from a measurement: in generated jungle and mangrove, a lantern was in sight in about 80% of places at 16 blocks and in 20 to 40% at 32. In an open swamp it was 92% at 48.
- **At the end of a road**, the marker stands on the nearest suitable place, usually 4 or 5 blocks from the last bit of road. In jungle and swamp that is straight ahead, so players walk towards it. At water it is on the shore beside the dock. It never stands on a road, on a pier, in front of a pier where boats leave, or against a house. Where the shore has no room, it floats beside the pier.
- The other markers are spread evenly between those two. Where a headland blocks the view, beacons stand closer together.
- No markers where the other side is in sight anyway: crossings up to about 120 blocks wide, and strips of jungle or swamp up to 16 blocks.
- Where a ferry crossing ends in a jungle or swamp there is no dock, so a marker stands at the shore. A lantern is harder to see than a fire, so the nearest beacon is closer to it.
- The place of a marker comes from the plan alone. Stepping aside for trees was tried and dropped: vanilla places jungle trees differently depending on the order in which chunks generate, so the markers moved too.
- A tree is only removed if it stands exactly where the marker goes. Leaves and bamboo are cleared up to 2 blocks around the lantern.
- Since milestone 6, the distances are settings, and 0 switches a kind of marker off.

## D23: Settings, stored routes and memory

**Decision:** chosen while building milestone 6, within D9, and accepted by the owner.

| Choice | Reason |
|---|---|
| The copy of the settings lies in the world's own folder, not with the plugin | It is copied and deleted together with the world |
| A world whose settings cannot be read gets no roads, with an error in the log | Roads with guessed settings would not fit the existing ones |
| Stored routes are thrown away when the plugin, the settings, the seed, the Minecraft version, or a data pack that changes world generation is different | Nobody has to remember to clear anything, and stored routes can never give another result than fresh ones |
| Plans that were not used for a while are forgotten | Memory use no longer grows with the explored area. A forgotten plan is read from disk |
| The width of the road is not a setting, unlike the first draft of the configuration | Docks, forks and the way roads join a street are all made for 3 blocks |
| The checks that run on a server are a separate plugin | The released plugin holds no test code |

## D24: Licence

**Decision (owner):** the MIT licence. Anyone may use, change and share the plugin, as long as the licence text stays with it. The text is in [LICENSE](../LICENSE) and inside the released jar.

## D25: Downloads

**Decision (owner):** the plugin can be downloaded from GitHub, as a release and as a package.

**Proposed:** the way it works.

| Choice | Reason |
|---|---|
| Pushing a tag such as `v1.0.0` starts it | Nothing is published by accident. The tag must match the version in the build file |
| GitHub builds the jar, after all unit tests pass | A release always matches the code of its tag |
| The release notes come from [CHANGELOG.md](../CHANGELOG.md) | Server owners must know whether an update plans roads differently. Without notes for a version, nothing is published |
| Releases are the download for server owners; the package is for build tools | GitHub asks for an access token to download any package, even a public one |
| Only actions made by GitHub itself are used | The workflow may publish in the repository, so the less outside code it runs, the better |

The checks that need a server, such as the ones in [RELEASE.md](RELEASE.md), do not run on GitHub. Run them before pushing a tag.

## Alternatives to building this

- **Existing mods** such as [Country Roads](https://github.com/ProfetGit/country-roads) and [RoadWeaver](https://www.curseforge.com/minecraft/mc-mods/roadweaver) do this, but need a mod loader and do not run on Paper. A short search found no Paper equivalent. Country Roads is "all rights reserved": useful for ideas, not code.
- **A datapack** cannot plan a route between two distant villages, so it is not a realistic option.
