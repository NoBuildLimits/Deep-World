Copyright (c) 2026 Leander Kioutsoukis

This Source Code Form is subject to the terms of the Mozilla Public
License, v. 2.0. If a copy of the MPL was not distributed with this
file, You can obtain one at https://mozilla.org/MPL/2.0/.

SPDX-License-Identifier: MPL-2.0

# DeepWorld

A Fabric mod that makes the world of Minecraft 26.4.1 far higher, deeper and wider:

- You can build and dig more than 68 billion blocks up and down, in every dimension.
- The world border can be more than 274 billion blocks away instead of 30 million.
- Only what is near a player is loaded, also up and down, so 1 GB of Java memory is still enough.
- Worlds from Minecraft can be opened and are converted once.
- You choose how far up and down players see, and where the void begins.

The exact numbers are under [Limits](#limits). New land is generated about 3.4 times slower than in Minecraft, see [Measurements](#measurements).

> **Early version.** The mod passes its automated client test. In the releases up to 1.2.0, the ground can stay too bright under a roof that was built far above it while the ground was not loaded; the source code here has the fix. It has hardly been played by a person yet. It makes no backups. Make a copy of your worlds first.

## What it does

- **Sections instead of columns.** Minecraft always loads, saves and sends a chunk over its full height. DeepWorld does this with 16×16×16 sections instead of full-height columns, and only with those near a player. A higher world therefore needs no more memory.
- **Bigger coordinates.** Minecraft stores positions in numbers that are too small for these distances. DeepWorld makes them larger in the game's own code. For this it makes a second game jar from Minecraft's, which stays as it is.
- **Worlds from Minecraft.** Minecraft keeps its chunks in files of full-height columns. DeepWorld copies them into its own format when a world is first opened. Minecraft's chunk files stay as they are, and what you build afterwards is not in them. Chunks that were not finished, or are so damaged that Minecraft could not read them either, are generated again.
- **Worlds from earlier versions.** A world from an earlier release of DeepWorld opens as it is. Each part of it is brought to the form of the new Minecraft version when it is loaded, and stored in it when it is saved. There is no way back to the older version, so make a copy first.
- **Multiplayer.** Minecraft lets players join without the mods of the server. DeepWorld is needed on the server and on every client. The versions do not have to be the same: if two of them do not fit together, the player is refused with a message that names the version to install. Players without DeepWorld also get a button that opens this page.
- **World settings.** Options > DeepWorld...

It does not add any terrain: above and below Minecraft's normal height there is only air, and the Nether and the End look the same as in Minecraft. Worlds from earlier development versions of DeepWorld are refused. How movement and graphics behave very far out has not been checked by a person.

Do not open a world from DeepWorld without the mod. Minecraft does not refuse it, but cannot see what is in it and generates new land instead.

### Limits

| | Minecraft | DeepWorld |
| --- | --- | --- |
| Highest block, Overworld | 319 | 68,719,476,735 |
| Lowest block, Overworld | −64 | −68,719,476,736 |
| Highest and lowest block, Nether and End | 255 and 0 | the same as in the Overworld |
| World border, X and Z | ±29,999,984 | ±274,877,906,928 |

### Settings

| Setting | What it does |
| --- | --- |
| Vertical view distance | How many sections players see up and down, from 2 to 32. The default is the same as across. |
| Vertical simulation distance | How many sections up and down of a player mobs move, crops grow and redstone works, from 2 to 32. The default is the simulation distance. |
| Void depth | How far below the world's floor the void hurts, or not at all. The default is 64 blocks, as in Minecraft. A larger number or Off lets you build deeper without being hurt. |
| Generation threads | How many CPU cores generate new land. The default is Auto: half of the logical cores, up to 4, or one if there are 4 or fewer. Open a world again after changing this. |

- Each world has its own settings. Open a world to change them.
- On a server, only operators can change them.

### Measurements

Measured with DeepWorld 1.0.0 on Minecraft 26.3, on a Ryzen 7 9800X3D (8 cores, 16 threads). Results on other computers will differ.

Generating new land on a server, three runs each:

| | Minecraft | DeepWorld |
| --- | --- | --- |
| Chunks per second | 111 to 119 | 33 to 34 |
| CPU time | 58 to 61 s | 136 to 146 s |
| Size of the world on the disk | 29 MB | 41 MB |

For weak computers, two cores of this PC were slowed down until they matched the score of a weaker processor. Render distance 8, simulation distance 4, both also vertically, 1366×768, with nearly the same settings as under [Config](#config) and a limit of 70 fps. Six scenes were measured: joining a new world, standing still, turning quickly, fighting 60 mobs, flying into new land and standing in finished land.

| Processor (PassMark multithread) | Average fps in the six scenes | Slowest 1 % of the frames, worst scene |
| --- | --- | --- |
| 1,100 | 40 to 56 | from 115 ms |
| 1,800 | 53 to 59 | from 90 ms |
| 2,451 (Intel Core i5-5250U) | 55 to 60 | from 58 ms |
| 3,300 | 58 to 60 | from 39 ms |
| 5,000 | 59 to 60 | from 27 ms |

With 1,100, mobs move in slow motion during the fight. The game got 12 % less than each score, because the operating system needs some of it too. The PC drew a larger window to make up for its faster graphics, and used Vulkan instead of OpenGL. Slower memory, a smaller processor cache and macOS were not simulated.

From this, a computer needs about:

| | Playable, with stutters | Smooth |
| --- | --- | --- |
| Frames per second | above 30 | at least 30 in 99 % of the frames, 60 on average |
| Processor (PassMark multithread) | 1,800, two cores with four threads | 5,000 |
| Graphics | Intel HD Graphics 6000 or better, OpenGL 3.3 | the same |
| Memory | 8 GB | 8 GB |

The game took up to 1.9 GB, and integrated graphics need about 1 GB more. 4 GB may therefore not be enough.

### Same worlds

Land is generated by Minecraft's own code. Only where trees or other features of neighbouring chunks overlap can the result differ from Minecraft, where it depends on which chunk was generated first. DeepWorld always uses the same order, so the same seed gives the same world, no matter where you go first. For that, it has to place trees, ores and buildings nine times per chunk instead of once, which takes more time.

## Install

1. Install [Fabric Loader](https://fabricmc.net/use/) 0.20.1 or newer for Minecraft 26.4.1. Java 25 is needed.
2. Put `deepworld-1.2.0.jar` from the branch [`releases`](../../tree/releases) and [Fabric API](https://modrinth.com/mod/fabric-api) for Minecraft 26.4.1 into the `mods` folder.
3. Start the game once. It makes the second game jar and stops with a message that names a JVM argument.
4. In the launcher, open Installations, edit the one with Fabric, and under More options add this to the end of the JVM arguments, after a space: `-Dfabric.gameJarPath.client=deepworld/deepworld-game-26.4.1-client.jar`. Then start the game again.

When you update DeepWorld, delete its old jar in the `mods` folder. The game then makes the second jar again and stops once more. The argument stays the same, except for the number of the Minecraft version in it.

On a server, steps 1 and 2 are the same. Then:

1. In the folder of the server, run `java -jar mods/deepworld-1.2.0.jar server.jar`, where `server.jar` is Mojang's server jar. This makes `server-deepworld.jar`. Do it again after each update of DeepWorld.
2. Write `serverJar=server-deepworld.jar` into `fabric-server-launcher.properties` and start the server.

## Config

`deepworld.json` in the folder of each world

| Key | Values |
| --- | --- |
| `verticalViewDistance` | `"2"` to `"32"`, or `"0"` (default): the same as across |
| `verticalSimulationDistance` | `"2"` to `"32"`, or `"0"` (default): the simulation distance |
| `voidDepth` | Number of blocks, `"64"` (default), or `"off"` |
| `generationThreads` | `"1"` to the number of logical cores, or `"0"` (default): Auto |

A key that is missing has its default. Close the world before you change the file. Do not delete it or change its other entries, because DeepWorld recognises its worlds by them.

Most other mods should keep working, because the changed game still accepts Minecraft's smaller coordinates. Beyond about 2.1 billion blocks, such mods may get wrong positions. If a part of another mod does not fit, DeepWorld leaves that part out and writes a warning into the log. This includes the events of Fabric API that tell a server mod when a player hits, uses or breaks a block or uses an item. Do not rely on mods that protect land or log changes: without these events, they may do nothing.

On a weak computer, replace the JVM arguments of the launcher with these, but keep the one from [Install](#install):

```
-Xmx1G -XX:MetaspaceSize=160M -Dmax.bg.threads=1 -XX:CICompilerCount=2 -XX:G1HeapRegionSize=4M -XX:-ClassUnloadingWithConcurrentMark -XX:InitiatingHeapOccupancyPercent=50 -XX:-G1UseAdaptiveIHOP -XX:G1ReservePercent=20 -DMC_DEBUG_ENABLED -DMC_DEBUG_ALLOW_LOW_SIM_DISTANCE
```

- The last two allow a simulation distance below 5.
- For even less memory, use `-Xmx768M` and `-XX:G1HeapRegionSize=2M`. In a test in which the game was allowed only 1.5 GB in total, it still ran, but froze once for 1.7 seconds while joining a new world.
- Turn off clouds, entity shadows, vignette, improved transparency and cutout leaves. Set particles to decreased, entity distance to 50 %, mipmap levels to 2 and biome blend to 3×3.
- Set the frame rate limit to 60 or more. A limit of 30 made the game less smooth.

## Problems

Start the game without your other mods to check whether DeepWorld is the cause. If it is, please open an issue with `logs/latest.log`, the list of your mods, and what you did.

## Development

Needs Java 25.

Run `gradlew genSources gameBase -PdeepworldGame=vanilla` once to decompile Minecraft, then `gradlew gameJar` to make the changed game from `patches/`. After that, `gradlew build` builds `build/libs/deepworld-1.2.0.jar`. The source of the tests is not published.

To change the game itself, edit `game/src` and run `gradlew makeGamePatches`.

### Version numbers

In 1.2.0, the first number goes up when the mod is rebuilt in a big way, the middle one for each new version of Minecraft (1.0: 26.3, 1.1: 26.4, 1.2: 26.4.1), and the last one for each update of the mod for that version of Minecraft.

## License

[Mozilla Public License 2.0](LICENSE)

DeepWorld is not an official Minecraft product and is not approved by or associated with Mojang or Microsoft.

Made with the help of [Claude](https://claude.com) (Anthropic)
