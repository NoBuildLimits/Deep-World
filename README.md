Copyright (c) 2026 Leander Kioutsoukis

This Source Code Form is subject to the terms of the Mozilla Public
License, v. 2.0. If a copy of the MPL was not distributed with this
file, You can obtain one at https://mozilla.org/MPL/2.0/.

SPDX-License-Identifier: MPL-2.0

# DeepWorld

A Fabric mod for Minecraft 26.3 that loads and saves the world in 16×16×16 sections instead of full-height columns:

- Build and dig from Y −68 719 476 736 to 68 719 476 735, in every dimension.
- Walk and build out to X/Z ±274 877 906 928 (2^38 − 16, the world border's limit), in every dimension.
- Only the sections around a player are in memory and sent over the network, not whole columns.
- It runs in 1 GB of Java memory.

> **Early version.** There is no recorded full run of the automated client test on this code, and no playtest by a person. DeepWorld makes no backups: make a copy of your worlds first.

## What it does

DeepWorld changes how the world is stored, loaded and sent. It adds no terrain of its own: outside Minecraft's normal height the world is empty, and the Nether and the End look as they always do. There are no new commands.

### Settings

Each world has its own settings, under Options > DeepWorld...

| Setting | What it does |
| --- | --- |
| Vertical view distance | How far up and down players see |
| Vertical simulation distance | How far up and down of a player mobs move, crops grow and redstone works |
| Void depth | How far below the world's floor the void hurts, or not at all |
| Generation threads | How many processor cores make new terrain. Changes the next time the world opens. |

### Your worlds

- A Minecraft world is converted once, when it is first opened with DeepWorld. Its own files are left as they are, and nothing you do afterwards is written back to them.
- A world saved by an earlier development version of DeepWorld is refused.

### Multiplayer

DeepWorld is needed on the server and on every client. The versions do not have to be the same, as long as they can play together. A client without DeepWorld, or with a version that does not fit, is refused with a message that names the version to install.

### Other mods

Mods built against Minecraft's own classes mostly keep working, because the game keeps methods with Minecraft's `int` positions next to the larger ones. A mixin of another mod that no longer fits is left out, with a warning in the log.

## Install

You need Minecraft 26.3, [Fabric Loader](https://fabricmc.net/use/) 0.20.1 or newer, [Fabric API](https://modrinth.com/mod/fabric-api) for 26.3 and Java 25.

DeepWorld changes the game's own position types, which a mod cannot do from the outside. It therefore runs on a game jar made from Minecraft's own. The mod carries only the difference and makes that jar on your computer.

**Client**

1. Put the DeepWorld jar and Fabric API into the `mods` folder and start the game once. It stops with a message that names a JVM argument.
2. Add the argument to the JVM arguments of the installation in the launcher: `-Dfabric.gameJarPath.client=deepworld/deepworld-game-26.3-client.jar` (relative to the game folder).
3. Start the game again.

After an update of DeepWorld the game stops once more and makes the jar again. The argument stays the same.

**Server**

1. Run `java -jar deepworld-<version>.jar server.jar` with Mojang's server jar. This writes `server-deepworld.jar`.
2. Set `serverJar=server-deepworld.jar` in `fabric-server-launcher.properties`.
3. Put the DeepWorld jar and Fabric API into the `mods` folder and start the server.

## Problems

Please open an issue with `logs/latest.log`, the list of your mods, and what you did.

## Development

Needs Java 25.

```
./gradlew genSources gameBase -PdeepworldGame=vanilla
./gradlew gameJar
./gradlew build
```

The first command is needed only once and decompiles Minecraft. The second makes the changed game from `patches/`, and the third builds the mod in `build/libs/`. The source of the tests is not published.

To change the game itself, edit `game/src` and run `./gradlew makeGamePatches`.

## License

[Mozilla Public License 2.0](LICENSE)

DeepWorld is not an official Minecraft product and is not approved by or associated with Mojang or Microsoft.

Made with the help of [Claude](https://claude.com) (Anthropic)
