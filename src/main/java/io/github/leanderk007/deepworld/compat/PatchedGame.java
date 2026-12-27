/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.compat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipFile;

import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import io.github.leanderk007.deepworld.core.install.GameDelta;
import io.github.leanderk007.deepworld.core.install.Installer;

/**
 * Stops the game before it starts on Minecraft's own jar, and says how to start it on DeepWorld's.
 *
 * <p>DeepWorld's code is compiled against a game whose positions are {@code long}s (Goal 5); on Minecraft's own jar it
 * would fail at the first position. On a client this makes DeepWorld's game jar from the jar the game was started
 * with (see {@link Installer}) and names the JVM argument that selects it; on a server it names the command. A game jar
 * made from another build's delta (an update of DeepWorld under the same launch argument) is refused the same way and,
 * on a client, made again from Minecraft's own jar.
 *
 * <p>Called before the game's classes load (pre-launch); reads a class file, loads none.
 */
final class PatchedGame {

	private PatchedGame() {
	}

	static void require() {
		ClassLoader loader = PatchedGame.class.getClassLoader();
		String intro;
		try (InputStream game = loader.getResourceAsStream(VEC3I)) {
			if (game == null) {
				// No game to look at (a test): nothing to refuse.
				return;
			}
			if (!isDeepWorlds(game)) {
				intro = "DeepWorld changes the game's own position types and cannot run on Minecraft's own jar. ";
			} else {
				String shipped = shippedFingerprint(loader);
				// A development build ships no delta; its game is Loom's.
				if (shipped == null || shipped.equals(GameDelta.fingerprintOf(loader))) {
					return;
				}
				intro = "This game jar was made for another build of DeepWorld than the one in the mods folder. ";
			}
		} catch (IOException e) {
			intro = "DeepWorld could not read the game's classes (" + e.getMessage() + "), so it cannot tell whether they are its own. ";
		}
		FabricLoader fabric = FabricLoader.getInstance();
		String command = "java -jar <the DeepWorld jar in the mods folder> <Minecraft's " + (fabric.getEnvironmentType() == EnvType.CLIENT ? "client" : "server") + " jar>";
		if (fabric.getEnvironmentType() != EnvType.CLIENT) {
			throw new IllegalStateException(intro + "Make DeepWorld's server jar once with\n  " + command + "\nand start the server from the jar it writes.");
		}
		// Minecraft's own client jar: the game's origin when started on it, else still on the class path (a launcher puts it
		// there; -Dfabric.gameJarPath.client only puts DeepWorld's in its place).
		java.util.List<Path> candidates = new java.util.ArrayList<>(fabric.getModContainer("minecraft").map(game -> game.getOrigin().getPaths()).orElse(java.util.List.of()));
		for (String entry : System.getProperty("java.class.path", "").split(java.io.File.pathSeparator)) {
			if (!entry.isEmpty()) {
				candidates.add(Path.of(entry));
			}
		}
		Path minecraftJar = candidates.stream().filter(PatchedGame::isMojangsClientJar).findFirst().orElse(null);
		if (minecraftJar == null) {
			throw new IllegalStateException(intro + "Make DeepWorld's game jar once with\n  " + command + "\nand follow what it prints.");
		}
		Installer.Result made;
		try {
			byte[] delta = Installer.delta(loader);
			Path target = fabric.getGameDir().resolve("deepworld").resolve("deepworld-game-" + GameDelta.minecraftVersion(delta) + "-client.jar");
			made = Installer.install(minecraftJar, delta, target);
		} catch (IOException | RuntimeException e) {
			throw new IllegalStateException(intro + "Its game jar could not be made from " + minecraftJar + ": " + e.getMessage()
					+ "\nMake it by hand with\n  " + command + "\nand follow what it prints.", e);
		}
		throw new IllegalStateException(intro + "Its game jar has just been made from yours. " + Installer.instructions(made, fabric.getGameDir()) + "\nThen start the game again.");
	}

	private static final String VEC3I = "net/minecraft/core/Vec3i.class";

	/** A client jar whose {@code Vec3i} is Minecraft's own, not one DeepWorld made. */
	private static boolean isMojangsClientJar(Path path) {
		if (!Files.isRegularFile(path)) {
			return false;
		}
		try (ZipFile zip = new ZipFile(path.toFile())) {
			var vec3i = zip.getEntry(VEC3I);
			if (zip.getEntry("net/minecraft/client/main/Main.class") == null || vec3i == null) {
				return false;
			}
			try (InputStream in = zip.getInputStream(vec3i)) {
				return !isDeepWorlds(in);
			}
		} catch (IOException e) {
			return false;
		}
	}

	/** The fingerprint of the delta in DeepWorld's own jar, or null (a development build has none). */
	private static String shippedFingerprint(ClassLoader loader) throws IOException {
		try {
			return GameDelta.fingerprint(Installer.delta(loader));
		} catch (IOException e) {
			if (loader.getResource(Installer.DELTA_RESOURCE) == null) {
				return null;
			}
			throw e;
		}
	}

	/** Whether {@code vec3i}, the bytes of {@code Vec3i.class}, is DeepWorld's: its {@code getX} gives a {@code long}. */
	private static boolean isDeepWorlds(InputStream vec3i) throws IOException {
		boolean[] found = {false};
		new ClassReader(vec3i).accept(new ClassVisitor(Opcodes.ASM9) {
			@Override
			public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
				found[0] |= name.equals("getX") && descriptor.equals("()J");
				return null;
			}
		}, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
		return found[0];
	}
}
