# Minebahn

Zero effort AI generated paper plugin for my personal enjoyment. Gets updates whenever I feel like it. Or when you fork it and ask Claude to do it for you.

## What does it do?

Creates a road network connecting villages.

The roads are part of world generation, like any other structure: they are there when you first explore the land. The same seed, data packs and settings always give the same roads. Players do not have to install anything.

![Map of a road network between 27 villages](docs/maps/network.png)

*6000 x 6000 blocks of seed 1234, drawn with `/roads map 3000`. Red circles are villages, brown lines are roads, white dashes are ferry crossings.*

- **Network:** a village gets roads to at most three neighbours, and rarely a fourth to prevent villages being cut off or a very long detour. Roads never cross each other.
- **Land:** roads go around small peaks and use slabs and stairs, so you never have to jump. The blocks match the biome.
- **Rivers:** up to 48 blocks wide, the water is made shallow enough to walk through. There are no bridges.
- **Wide water:** a small dock on each side. On long crossings, signal fires lead you to the other side. Bring your own boat.
- **Villages near the ocean** get a dock of their own.
- **Jungle and swamp** stay wild. The road stops at the edge, lanterns show the way, and the road continues on the other side.

| | |
|---|---|
| ![Village with roads, seen from above](docs/maps/m4-village.png) | ![Road along a steep hillside](docs/maps/m4-steep.png) |
| Roads continue the streets of a village | A road along a hillside |
| ![Shallow crossing through a river](docs/maps/m5-ford.png) | ![Road that ends at a dock](docs/maps/m5-village-dock.png) |
| A shallow crossing | A village dock at the ocean |

*Drawn from the blocks in generated worlds. The slanted views leave out trees.*

## Install

You need a **Paper 26.3** server with **Java 25**. Other Minecraft versions and Folia do not work.

1. Download the `minebahn` jar from the [latest release](https://github.com/lieuwestra/minebahn/releases/latest).
2. Copy it to the `plugins` folder of your server.
3. If your world is not called `world`, create `plugins/Minebahn/config.yml` with its name before you start the server:

   ```yaml
   worlds: [my_world]
   ```

4. Start the server with a new world. In an existing world, only newly generated land gets roads.

## Commands

For operators, and anyone with the permission `minebahn.admin`.

| Command | What it does |
|---|---|
| `/roads info` | Shows the nearest road and villages |
| `/roads map [radius]` | Saves a map of the roads around you as a picture |
| `/roads stats` | Shows planning times and stored routes |

## Settings

You can change how far apart linked villages may be, the biomes without roads, the width of water crossings, the distance between markers, and the blocks of the road. They are all explained in [config.yml](src/main/resources/config.yml).

**A world keeps the settings it started with**, so choose them before you create the world. [Using Minebahn](docs/USAGE.md) explains how to change them later, which files you can delete, and what happens when you update.

## Good to know

- Not every village is connected. Villages more than 4000 blocks apart, or with more than 2000 blocks of water between them, are not linked by default.
- Only the overworld gets roads, and only if the world generates structures.
- In a speed test, generating land took about 6% longer with roads.
- Superflat worlds, and other plugins that change world generation, have not been tested.

## Fork it

You need JDK 25.

`./gradlew build` runs the unit tests and builds the plugin, `build/libs/minebahn-<version>.jar`. The `minebahn-probe` jar next to it only contains tests. `./gradlew runServer` starts a test server in the `run` folder; it stops the first time, until you accept the Minecraft EULA in `run/eula.txt`.

To publish a version, on this repository or your fork:

1. Set `version` in `build.gradle.kts`, and describe the changes in [CHANGELOG.md](CHANGELOG.md) under a heading with that version.
2. Push the commit, and then a tag with the same version, such as `v1.0.0`.

GitHub then tests and builds it, and publishes a release with the jar. In a fork, first switch on workflows in the *Actions* tab. The jar is also published as the Maven package `dev.minebahn:minebahn`, for build tools. GitHub asks for an access token to download packages, so use the release if you only want the plugin.

These documents tell you, or Claude, how it works and why:

| Document | Contents |
|---|---|
| [Specification](docs/SPEC.md) | What the plugin must do, how it works, and the parts of the code |
| [Decisions](docs/DECISIONS.md) | Every choice, with the alternatives and the reasons |
| [Release report](docs/RELEASE.md) | Speed, checks and known limits |

The reports of the earlier steps: [feasibility](docs/FEASIBILITY.md), [planning](docs/PLANNING.md), [placement](docs/PLACEMENT.md), [roads](docs/ROADS.md), [water](docs/WATER.md) and [markers](docs/MARKERS.md).

## Licence

[MIT](LICENSE). Use it, change it and share it, as long as you keep the licence text with it.
