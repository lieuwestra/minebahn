# Milestone 6: release

Date: 2026-12-30. Paper 26.3 build 278, Java 25, 8 CPU threads. Version 1.0.0 is ready to use. [USAGE.md](USAGE.md) explains how to install and set it up; the choices behind it are in [D23](DECISIONS.md#d23-settings-stored-routes-and-memory).

## What is new

- **Settings:** all agreed values can be changed in `config.yml`, including the blocks of the road surface. Each world keeps the settings it started with.
- **Stored routes:** planned routes are kept on disk and read back after a restart.
- **Memory:** use no longer grows with the explored area.
- **Commands:** `/roads info` and `/roads stats`, besides `/roads map`.
- **Safety:** an error while building a road is logged and the land is generated anyway. Before, only errors while planning were caught.

The roads themselves did not change.

## Speed

Eight squares of 512 x 512 blocks at random places within 5000 blocks of the centre were generated with and without roads, as a tool for pregeneration does (seed 1234, 8192 chunks each way).

| | Without roads | With roads |
|---|---|---|
| Time in total | 113.6 s | 120.9 s, which is 6.4% more |
| Longest time between two ticks, per square | 53 to 69 ms | 53 to 75 ms |
| Memory in use after each square, for both worlds together | | 371 to 396 MB, not rising |
| First start of a new world, two seeds | 11.7 and 12.4 s | 12.1 and 15.2 s |

- Chunk generation had to wait for a plan 16 times, and 5 s at most. That happened because each square starts in land where nothing is planned yet.
- For a walking player, everything within 256 blocks is planned ahead. After a teleport to unexplored land, it can take a few seconds until chunks with a road appear. Neither was tried with real players.
- In a made-up world, the planner alone went over 30,000 x 30,000 blocks and planned 2079 roads. Memory in use stayed between 25 and 64 MB.

## Checks

| Check | Result |
|---|---|
| Server stopped halfway through generating roads, then restarted; compared with a world made in one go, 2 places | 0 road blocks different, nobody has to jump |
| Same, but the server crashed, 2 places | 0 road blocks different, nobody has to jump |
| Planned network compared with the version before, 2 seeds | Identical |
| Generated land compared with the version before, 12 places | Roads, fords, docks and markers the same (some markers moved after this, see D22). The only differences are river bottoms and jungle trees, which vanilla generates differently each time |
| Stored routes damaged in 12 ways | Same roads; only the damaged part is planned again |
| Data pack that moves villages | Stored routes are not used |
| Typing mistakes in the config, a wrong world name, a damaged settings file | Reported clearly in the log |
| Lowest and highest values of the settings | No crossing roads, no jumps, no road missed by a chunk |
| Unit tests | 51 pass |

## Known limits

- With `max-ferry-length` lower than the water on the way, two villages are left without a road, even if a longer way around exists.
- Superflat and other special world types were not tested.
- Not tried with other plugins that change world generation.

## Repeating the checks

Run `./gradlew build`, then `tools/test-server.sh <name> 26.3 <seed> <port> <parts>`. New parts are `half` and `crash`, which stop in the middle of the work so that `roads` can finish it on the next start, and `pregen`. The checks are a plugin of their own, `minebahn-probe`, and are not part of the released jar.
