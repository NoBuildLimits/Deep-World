Copyright (c) 2026 Leander Kioutsoukis

This Source Code Form is subject to the terms of the Mozilla Public
License, v. 2.0. If a copy of the MPL was not distributed with this
file, You can obtain one at https://mozilla.org/MPL/2.0/.

SPDX-License-Identifier: MPL-2.0

# DeepWorld releases

DeepWorld is a Fabric mod that lets you build far higher, deeper and further out in Minecraft. This branch holds the finished mod. The source code is on the branch [`main`](../../tree/main).

## All releases

| Version | Date | Minecraft | Status | Download |
| --- | --- | --- | --- | --- |
| [1.0.0](#100) | 29 December 2026 | 26.3 | Pre-release, newest | [deepworld-1.0.0.jar](https://github.com/leanderk007/Deep-World/releases/download/v1.0.0/deepworld-1.0.0.jar) |

Each version is for one version of Minecraft. The first number goes up when the mod is rebuilt in a big way, the middle one for each new version of Minecraft, and the last one for each update of the mod for that version of Minecraft.

## Install

> Make a copy of your worlds first. DeepWorld makes no backups, and the mod has hardly been used in normal play yet.

You need [Fabric Loader](https://fabricmc.net/use/), [Fabric API](https://modrinth.com/mod/fabric-api) and the jar from the table. DeepWorld runs on a game jar that it makes from Minecraft's own on your computer, so there is one more step than with other mods.

**Client**

1. Put DeepWorld and Fabric API into the `mods` folder and start the game once. It stops with a message that names a JVM argument.
2. Add the argument to the JVM arguments of the installation in the launcher: `-Dfabric.gameJarPath.client=deepworld/deepworld-game-26.3-client.jar`
3. Start the game again.

**Server**

1. Run `java -jar deepworld-1.0.0.jar server.jar` with Mojang's server jar. This writes `server-deepworld.jar`.
2. Set `serverJar=server-deepworld.jar` in `fabric-server-launcher.properties`.
3. Put DeepWorld and Fabric API into the `mods` folder and start the server.

When you update, delete the old DeepWorld jar. The client then stops once more and makes the game jar again. On a server, repeat step 1.

## Compatibility

| DeepWorld | Minecraft | Fabric Loader | Java | Fabric API |
| --- | --- | --- | --- | --- |
| 1.0.0 | 26.3 only | 0.20.1 or newer | 25 | Needed |

Forge, NeoForge and Quilt are not supported.

| System | 1.0.0 |
| --- | --- |
| Windows | Tested on Windows 11 |
| macOS, Linux | Should work, not tested |

| Where | 1.0.0 |
| --- | --- |
| Singleplayer | Passes the automated tests |
| Multiplayer | Needed on the server and on every client. Joining was tested with two players on one computer. |

| Other mod | 1.0.0 |
| --- | --- |
| Fabric API | Works, except for three parts that do not fit and are left out: the server events for hitting, using and breaking blocks and for using items, biomes added to the End, and a client event for loaded chunks. |
| Mods that protect land or log changes | **Do not rely on them.** Many use those server events, which never arrive, so they may protect or log nothing. |
| Others | Not tested. A part of a mod that does not fit is left out, with a warning in the log. |

## Changes

### 1.0.0

29 December 2026, for Minecraft 26.3. The first release.

**New**

- Build and dig from Y −68 719 476 736 to 68 719 476 735, in every dimension.
- Walk and build out to X/Z ±274 877 906 928.
- The world is loaded, saved and sent in cubes of 16×16×16 blocks instead of full-height columns.
- New settings for each world under Options > DeepWorld...: vertical view distance, vertical simulation distance, void depth and generation threads.
- A Minecraft world is converted when it is first opened. Its chunk files are only read.
- A player without DeepWorld gets a message with a button that opens the mod's page.

**Fixed**

- Nothing yet, as this is the first release.

**Known limits**

- There is no new terrain: outside Minecraft's normal height the world is empty.
- Making new terrain is about 3.4 times slower than in Minecraft (34 instead of 115 chunks per second on a server with 1 GB) and takes about 2.4 times the processor time. A new world takes about 40 % more space on the disk.
- What you do in a converted world is not written back to the Minecraft world.
- Far from the centre, drawing and movement may wobble. Compasses were not tested there.
- Mods that only know Minecraft's own positions may get wrong ones beyond ±2 147 483 647.
- Mobs appear cube by cube, so mob farms may behave differently.

The speeds were measured on one computer (Ryzen 7 9800X3D). Results on other computers will differ.

## License

DeepWorld is subject to the terms of the Mozilla Public License, v. 2.0. The full text is in [LICENSE](LICENSE), and the source code is on the branch `main`.

DeepWorld is not an official Minecraft product and is not approved by or associated with Mojang or Microsoft.

Made with the help of [Claude](https://claude.com) (Anthropic)
