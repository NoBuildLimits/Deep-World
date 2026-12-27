/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.core.install;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Build step: writes the delta between Minecraft's own jars and DeepWorld's game (see {@link GameDelta}).
 *
 * <p>Arguments: Minecraft's client jar, Minecraft's server jar (the inner one), DeepWorld's game jar, the Minecraft
 * version, the delta to write. An entry is client-only when Minecraft's server jar does not have it and, for an entry
 * that Minecraft does not have at all, when its name lies under {@code net/minecraft/client/} or
 * {@code com/mojang/blaze3d/}.
 */
public final class MakeGameDelta {

	private MakeGameDelta() {
	}

	public static void main(String[] args) throws IOException {
		if (args.length != 5) {
			throw new IllegalArgumentException("arguments: <client jar> <server jar> <DeepWorld game jar> <Minecraft version> <delta>");
		}
		Map<String, byte[]> client = GameDelta.readJar(Path.of(args[0]));
		Map<String, byte[]> server = GameDelta.readJar(Path.of(args[1]));
		Map<String, byte[]> deepWorld = classes(GameDelta.readJar(Path.of(args[2])));
		Map<String, byte[]> minecraft = new HashMap<>(server);
		for (Map.Entry<String, byte[]> entry : client.entrySet()) {
			byte[] onServer = server.get(entry.getKey());
			if (onServer != null && entry.getKey().endsWith(".class") && !Arrays.equals(onServer, entry.getValue())) {
				throw new IllegalStateException(entry.getKey() + " differs between Minecraft's client and server jars; one delta cannot serve both");
			}
			minecraft.put(entry.getKey(), entry.getValue());
		}
		Set<String> clientOnly = new HashSet<>();
		for (String path : deepWorld.keySet()) {
			boolean known = client.containsKey(path) || server.containsKey(path);
			if (known ? !server.containsKey(path) : path.startsWith("net/minecraft/client/") || path.startsWith("com/mojang/blaze3d/")) {
				clientOnly.add(path);
			}
		}
		Path target = Path.of(args[4]);
		Files.createDirectories(target.toAbsolutePath().getParent());
		try (OutputStream out = Files.newOutputStream(target)) {
			GameDelta.write(minecraft, deepWorld, clientOnly, args[3], out);
		}
		System.out.println("game delta: " + deepWorld.size() + " classes of DeepWorld's game, " + clientOnly.size() + " client-only, " + Files.size(target) + " bytes");
	}

	/** The class files only: the delta carries code, never Minecraft's assets or data. */
	private static Map<String, byte[]> classes(Map<String, byte[]> entries) {
		Map<String, byte[]> classes = new HashMap<>();
		for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
			if (entry.getKey().endsWith(".class")) {
				classes.put(entry.getKey(), entry.getValue());
			}
		}
		return classes;
	}
}
