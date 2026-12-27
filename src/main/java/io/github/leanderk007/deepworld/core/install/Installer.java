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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Makes DeepWorld's game jar from Minecraft's own (see {@link GameDelta}); the mod jar's main class.
 *
 * <p>{@code java -jar deepworld-<version>.jar <Minecraft's client jar or server jar> [<jar to write>]}. For the client
 * the result is given to Fabric Loader with {@code -Dfabric.gameJarPath.client=<jar>}; a server jar (Mojang's bundle)
 * becomes a bundle again, to be started in the place of Mojang's.
 *
 * <p>Plain Java, no Minecraft, no loader.
 */
public final class Installer {

	/** The delta's name in the mod jar. */
	public static final String DELTA_RESOURCE = "deepworld-game.delta";

	private static final String BUNDLE_VERSIONS = "META-INF/versions.list";
	private static final String CLIENT_MAIN = "net/minecraft/client/main/Main.class";

	private Installer() {
	}

	/** What {@link #install} made. */
	public record Result(Path jar, boolean client, boolean bundle, int entries, String minecraftVersion) {
	}

	public static void main(String[] args) {
		if (args.length < 1 || args.length > 2) {
			System.out.println("DeepWorld changes the game's own position types, so it runs on a game jar made from Minecraft's.");
			System.out.println("Usage: java -jar <this jar> <Minecraft's client jar or server jar> [<jar to write>]");
			System.out.println("  The client jar is versions/<version>/<version>.jar in the launcher's folder.");
			System.exit(args.length == 0 ? 0 : 2);
			return;
		}
		try {
			Path source = Path.of(args[0]);
			byte[] delta = delta(Installer.class.getClassLoader());
			Result result = install(source, delta, args.length == 2 ? Path.of(args[1]) : null);
			System.out.println("Wrote " + result.jar().toAbsolutePath() + " (" + result.entries() + " classes of DeepWorld's game for Minecraft " + result.minecraftVersion() + ").");
			System.out.println(instructions(result));
		} catch (IOException | RuntimeException e) {
			System.err.println("DeepWorld's game jar was not made: " + e.getMessage());
			System.exit(1);
		}
	}

	/** What to do with the jar that was made. */
	public static String instructions(Result result) {
		return instructions(result, null);
	}

	/**
	 * What to do with the jar that was made; a client jar inside {@code gameDir} (the launcher's working folder, may be
	 * null) is named relative to it, since a launcher may not honour quotes around a path with spaces (macOS's
	 * "Application Support").
	 */
	public static String instructions(Result result, Path gameDir) {
		if (result.client()) {
			Path jar = result.jar().toAbsolutePath();
			Path folder = gameDir == null ? null : gameDir.toAbsolutePath();
			String named = folder != null && jar.startsWith(folder) ? folder.relativize(jar).toString().replace('\\', '/') : quoted(jar.toString());
			return "Start the game with Fabric Loader and this JVM argument (in the launcher: Installations, Edit, More options, JVM arguments):\n"
					+ "  -Dfabric.gameJarPath.client=" + named;
		}
		if (result.bundle()) {
			return "Start the server from this jar in the place of Mojang's server jar (with Fabric's server launcher: name it in\n"
					+ "  fabric-server-launcher.properties as serverJar=" + result.jar().getFileName() + ").";
		}
		return "Start the server with Fabric Loader and this JVM argument:\n  -Dfabric.gameJarPath.server=" + quoted(result.jar().toAbsolutePath().toString());
	}

	private static String quoted(String path) {
		return path.contains(" ") ? "\"" + path + "\"" : path;
	}

	/** The delta shipped in the mod jar. */
	public static byte[] delta(ClassLoader loader) throws IOException {
		try (InputStream in = loader.getResourceAsStream(DELTA_RESOURCE)) {
			if (in == null) {
				throw new IOException("this DeepWorld jar holds no " + DELTA_RESOURCE + " (a development build?)");
			}
			return in.readAllBytes();
		}
	}

	/**
	 * Makes DeepWorld's game jar from {@code source}.
	 *
	 * @param target where to write it; null: next to {@code source}, named after it
	 */
	public static Result install(Path source, byte[] delta, Path target) throws IOException {
		Map<String, byte[]> entries = GameDelta.readJar(source);
		String minecraftVersion = GameDelta.minecraftVersion(delta);
		byte[] versions = entries.get(BUNDLE_VERSIONS);
		boolean bundle = versions != null;
		boolean client = !bundle && entries.containsKey(CLIENT_MAIN);
		String name = source.getFileName().toString().replaceFirst("\\.jar$", "");
		Path jar = target != null ? target : source.toAbsolutePath().resolveSibling(name + "-deepworld.jar");
		if (jar.toAbsolutePath().equals(source.toAbsolutePath())) {
			throw new IOException("the jar to write is the jar to read; Minecraft's own jar is never written over");
		}
		ByteArrayOutputStream made = new ByteArrayOutputStream();
		int count;
		if (bundle) {
			// Mojang's server jar is a bundle: "<sha256>\t<id>\t<path>" names the game's jar inside it.
			String[] line = new String(versions, StandardCharsets.UTF_8).strip().split("\t");
			if (line.length != 3) {
				throw new IOException("the server jar's " + BUNDLE_VERSIONS + " is not one line of hash, version and path");
			}
			String inner = "META-INF/versions/" + line[2];
			byte[] game = entries.get(inner);
			if (game == null) {
				throw new IOException("the server jar has no " + inner);
			}
			ByteArrayOutputStream patched = new ByteArrayOutputStream();
			count = GameDelta.apply(new ByteArrayInputStream(game), delta, false, patched);
			entries.put(inner, patched.toByteArray());
			String hash = HexFormat.of().formatHex(GameDelta.sha256(patched.toByteArray()));
			entries.put(BUNDLE_VERSIONS, (hash + "\t" + line[1] + "\t" + line[2]).getBytes(StandardCharsets.UTF_8));
			try (ZipOutputStream zip = new ZipOutputStream(made)) {
				for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
					ZipEntry zipEntry = new ZipEntry(entry.getKey());
					zipEntry.setTime(0L);
					zip.putNextEntry(zipEntry);
					zip.write(entry.getValue());
					zip.closeEntry();
				}
			}
		} else {
			try (InputStream in = Files.newInputStream(source)) {
				count = GameDelta.apply(in, delta, client, made);
			}
		}
		Path parent = jar.toAbsolutePath().getParent();
		Files.createDirectories(parent);
		Path temporary = parent.resolve(jar.getFileName() + ".tmp");
		try (OutputStream out = Files.newOutputStream(temporary)) {
			made.writeTo(out);
		}
		Files.move(temporary, jar, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
		return new Result(jar, client, bundle, count, minecraftVersion);
	}
}
