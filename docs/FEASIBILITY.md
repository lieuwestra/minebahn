# Milestone 1: feasibility report

Date: 2026-12-29. Paper 26.3 build 278 and Paper 26.4.1 build 94 (beta), Java 25, 8 CPU threads.

**Conclusion: the approach works. Continue with D2 (internals) and D3 (placement during chunk generation).**

## Results

| Question | Result | Verdict |
|---|---|---|
| Do predicted villages match real ones? | 2352 of 2352 grid cells right over 3 seeds. All 590 villages had identical type, buildings and street ends. | Yes |
| Is predicted ground height right? | Exact for 87 to 99% of columns depending on landscape; within 3 blocks for 95 to 99.7% | Yes, with a correction while placing |
| Is predicted water right? | 96 to 100%, except swamp (92 to 94%), where we do not build | Yes, with a check while placing |
| Is the predicted biome edge right? | 99.3 to 100% | Yes |
| Is planning fast enough? | About 0.6 s of background CPU time per link, about 1% of the cost of generating the land (estimate, see below) | Yes |
| Can chunk generation safely wait for a plan? | 576 chunks generated with cold plans, no deadlock | Yes |
| Does "own land" (D15) give ugly routes? | 120 links planned, none failed. Half cost nothing extra; 1 cost more than 25% extra (worst: 43%) | Yes, keep it |
| Do trees damage the road? | Neighbouring leaves hang into 0.9% of road columns; 3 of 23,232 columns had a cut-off trunk | Minor, fixable |

The network also looks as designed on real biome maps: about 1.2 links per village, with 3 to 9 links over 2000 blocks per 150 to 185 villages.

## Costs measured on 26.3

| Lookup | Time |
|---|---|
| Ground height of one column | 0.3 ms; scales well to 4 threads |
| Biome | 0.005 ms |
| Does this cell have a village? | 0.4 ms |
| Full village layout | about 200 ms |

A link took 1600 to 2100 height lookups on a 16-block grid, including an unrestricted comparison search. There is roughly one village per 4000 chunks. Planning therefore adds an estimated 0.2 ms per chunk, against about 17 ms per chunk for generation itself in this test.

The waiting test deliberately used over 100 times more planning than that. Even then generation took 18.2 s instead of 10.1 s.

## What this changes in the design

1. **Two village checks.** Links use the fast yes/no check and the candidate position. The full layout is only computed for villages that get a road.
2. **Start with a 16-block route grid**, not 8. An 8-block grid needs up to four times as many lookups.
3. **Correct while placing.** Caves opening at the surface and small ponds are not in the prediction. Placement must look at the real blocks near the planned height.
4. **Never read village layouts back from saved chunks.** Piece boxes loaded from disk differ from the freshly generated ones, although type and street ends match. Always use the prediction.
5. **Clear overhanging leaves** from the neighbouring chunk's step as well.
6. **Filter street ends.** Villages report about 20 ends each, many of them short stubs between houses. Only those on the outside are useful for roads.

## One jar cannot serve both versions

Paper 26.4.1 changed seven of the internal methods we use, so a jar built for 26.3 does not start there. Adapting the code took a handful of changed lines, and the adapted copy passed: 256 of 256 cells right, 66 of 66 village layouts identical, the same terrain accuracy, and the same routes.

Decided afterwards: 26.3 is the only supported version for now (D1).

## Not tested yet

- Links over 2000 blocks routed through waypoints (D17)
- Terrain or village datapacks
- Speed of generation with real roads rather than a test road
- Lookup speed on 26.4.1

## Repeating the test

*Newer checks are listed in [RELEASE.md](RELEASE.md#repeating-the-checks).* `./gradlew assemble`, then `tools/test-server.sh <name> <version> <seed> <port> <parts>`, where parts is a comma-separated choice of `villages`, `terrain`, `network`, `timing`, `populator`. The original `routes` part, which compared routes with and without the "own land" rule, was replaced by `network`, which runs the real planner. Use a new name each time: a reused world causes false layout differences (see point 4). Results are the `PROBE` lines in `run/<name>/out.log`. The `run` folder is not meant for version control.
