# Using Minebahn

For server owners. Minebahn needs Paper 26.3 and Java 25. Players need nothing.

## Install

1. Download the `minebahn` jar from the [latest release](https://github.com/lieuwestra/minebahn/releases/latest) and copy it to the `plugins` folder.
2. Is your world not called `world`? Then create `plugins/Minebahn/config.yml` **before the first start**, with your world's name: `worlds: [my_world]`. The settings you leave out get their standard value.
3. Start the server with a new world.

An existing world also works, but only new chunks get roads. They begin at the edge of explored land.

## Settings

`plugins/Minebahn/config.yml` describes every setting. Restart after a change; there is no reload.

**A world keeps the settings it started with.** Minebahn copies them to `minebahn/settings.yml` in the folder of that world, for example `world/dimensions/minecraft/overworld/minebahn/settings.yml`. A later change of the config therefore only affects new worlds. To change an existing world, edit its own copy. Roads that are half explored then no longer fit together at the edge of explored land.

If the config or a world's copy cannot be read, that world gets no roads and the log says `NO ROADS`. Solve this quickly: chunks that generate in the meantime stay without roads.

## Commands

| Command | What it does |
|---|---|
| `/roads info` | Shows the nearest road and villages. Click on coordinates to prepare a teleport |
| `/roads map [radius]` | Draws the network around you, 200 to 5000 blocks, and saves it in `plugins/Minebahn/maps` |
| `/roads stats` | Shows planning times, stored routes, and how often chunks had to wait for a plan |

Operators can use them, and anyone with the permission `minebahn.admin`.

## Files

| File | Safe to delete? |
|---|---|
| `minebahn/settings.yml` in the world's folder | **No.** Without it, the world takes the current config |
| `minebahn/cache/` in the world's folder | Yes, while the server is stopped. Routes are planned again and come out the same |
| `plugins/Minebahn/maps/` | Yes |

## Updates

- [CHANGELOG.md](../CHANGELOG.md) lists what is new in each version. Remove the old jar when you add a new one.
- A new version of the plugin plans every route again. If that version changes how routes are planned, roads may not fit together at the edge of explored land, as after a Minecraft terrain update.
- The same goes for data packs that change terrain, biomes or villages.
- Each version of Minebahn works with one Paper version (D1).
