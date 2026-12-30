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
| [1.2.1](#121) | 30 December 2026 | 26.4.1 | Pre-release, newest | [deepworld-1.2.1.jar](https://github.com/NoBuildLimits/Deep-World/releases/download/v1.2.1/deepworld-1.2.1.jar) |
| [1.2.0](#120) | 30 December 2026 | 26.4.1 | Pre-release | [deepworld-1.2.0.jar](https://github.com/NoBuildLimits/Deep-World/releases/download/v1.2.0/deepworld-1.2.0.jar) |
| [1.1.1](#111) | 30 December 2026 | 26.4 | Pre-release, newest for 26.4 | [deepworld-1.1.1.jar](https://github.com/NoBuildLimits/Deep-World/releases/download/v1.1.1/deepworld-1.1.1.jar) |
| [1.1.0](#110) | 30 December 2026 | 26.4 | Pre-release | [deepworld-1.1.0.jar](https://github.com/NoBuildLimits/Deep-World/releases/download/v1.1.0/deepworld-1.1.0.jar) |
| [1.0.0](#100) | 29 December 2026 | 26.3 | Pre-release | [deepworld-1.0.0.jar](https://github.com/NoBuildLimits/Deep-World/releases/download/v1.0.0/deepworld-1.0.0.jar) |

Each version is for one version of Minecraft. The first number goes up when the mod is rebuilt in a big way, the middle one for each new version of Minecraft, and the last one for each update of the mod for that version of Minecraft.

## Install

> Make a copy of your worlds first. DeepWorld makes no backups, and the mod has hardly been used in normal play yet.

You need [Fabric Loader](https://fabricmc.net/use/), [Fabric API](https://modrinth.com/mod/fabric-api) and the jar from the table. DeepWorld runs on a game jar that it makes from Minecraft's own on your computer, so there is one more step than with other mods.

**Client**

1. Put DeepWorld and Fabric API into the `mods` folder and start the game once. It stops with a message that names a JVM argument.
2. Add the argument to the JVM arguments of the installation in the launcher: `-Dfabric.gameJarPath.client=deepworld/deepworld-game-26.4.1-client.jar`, with your version of Minecraft in place of 26.4.1
3. Start the game again.

**Server**

1. Run `java -jar deepworld-1.2.1.jar server.jar` with Mojang's server jar. This writes `server-deepworld.jar`.
2. Set `serverJar=server-deepworld.jar` in `fabric-server-launcher.properties`.
3. Put DeepWorld and Fabric API into the `mods` folder and start the server.

When you update, delete the old DeepWorld jar. The client then stops once more and makes the game jar again; for a new version of Minecraft, change the number in the argument too. On a server, repeat step 1.

Worlds from an older release of DeepWorld open in a newer one and are brought to its form as they are loaded. There is no way back, so make a copy first.

## Compatibility

| DeepWorld | Minecraft | Fabric Loader | Java | Fabric API |
| --- | --- | --- | --- | --- |
| 1.2.1, 1.2.0 | 26.4.1 only | 0.20.1 or newer | 25 | Needed |
| 1.1.1, 1.1.0 | 26.4 only | 0.20.1 or newer | 25 | Needed |
| 1.0.0 | 26.3 only | 0.20.1 or newer | 25 | Needed |

Forge, NeoForge and Quilt are not supported.

| System | 1.0.0 to 1.2.1 |
| --- | --- |
| Windows | Tested on Windows 11 |
| macOS, Linux | Should work, not tested |

| Where | 1.2.1 and 1.1.1 | 1.2.0 and 1.1.0 | 1.0.0 |
| --- | --- | --- | --- |
| Singleplayer | Passes the automated tests | Passes the automated tests, except for one on sky light, see the known limits of [1.2.0](#120) | Passes the automated tests |
| Multiplayer | Needed on the server and on every client. Joining was not tested again. | Needed on the server and on every client. Joining was tested with one player on the same computer. | Needed on the server and on every client. Joining was tested with two players on one computer. |

| Other mod | 1.0.0 to 1.2.1 |
| --- | --- |
| Fabric API | Works, except for three parts that do not fit and are left out: the server events for hitting, using and breaking blocks and for using items, biomes added to the End, and a client event for loaded chunks. |
| Mods that protect land or log changes | **Do not rely on them.** Many use those server events, which never arrive, so they may protect or log nothing. |
| Others | Not tested. A part of a mod that does not fit is left out, with a warning in the log. |

| World from | Opens in 1.2.x | Opens in 1.1.x |
| --- | --- | --- |
| DeepWorld 1.1.x | Yes | Yes |
| DeepWorld 1.0.0 | Yes | Yes |
| Minecraft | Yes, converted once | Yes, converted once |
| A newer version | – | No |

## Changes

### 1.2.1

30 December 2026, for Minecraft 26.4.1. The same changes as in 1.1.1.

**Fixed**

- Ground that was not loaded while a roof was built far above it kept full sunlight, and the light a player saw could differ from the server's. Saved sky light is now compared with what sees the sky, and only what does not fit is worked out again. Existing worlds are corrected as they load.
- The links in the mod lead to the page's new address.

**Known limits**

- The same as in [1.1.1](#111).

### 1.2.0

30 December 2026, for Minecraft 26.4.1. The same as 1.1.0, for the newer Minecraft.

**New**

- Runs on Minecraft 26.4.1. Worlds from 1.0.0 and 1.1.0 open and are brought to the new form by themselves.

**Known limits**

- The same as in [1.1.0](#110).

### 1.1.1

30 December 2026, for Minecraft 26.4.

**Fixed**

- Ground that was not loaded while a roof was built far above it kept full sunlight, and the light a player saw could differ from the server's. Saved sky light is now compared with what sees the sky, and only what does not fit is worked out again. Existing worlds are corrected as they load.
- The links in the mod lead to the page's new address.

**Known limits**

- Those of [1.1.0](#110), except for the sky light.

### 1.1.0

30 December 2026, for Minecraft 26.4.

**New**

- Runs on Minecraft 26.4.
- Worlds from 1.0.0 open and are brought to the new form by themselves, each part when it is loaded. Blocks, containers, structures and light stay as they were.

**Fixed**

- Random numbers for new land were rounded too early. A few biome borders and blocks in the End were therefore different from Minecraft with the same seed. In the areas compared, all biomes and all blocks of the End are now the same.

**Known limits**

- In a world from 1.0.0, single blocks at a biome border can get the neighbouring biome, where saved land meets land that is not loaded. In a test, this happened in 16 of 9,572 sections, with up to 3 of 68 checked blocks each. No blocks change.
- Ground can keep full sunlight under a roof that was built far above it while the ground was not loaded, and the light a player sees can differ from the server's there. 1.0.0 does this too. Fixed in 1.1.1 and 1.2.1.
- The speed was not measured again. The other limits are those of [1.0.0](#100).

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
