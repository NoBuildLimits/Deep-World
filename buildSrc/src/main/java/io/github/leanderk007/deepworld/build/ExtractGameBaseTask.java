/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */

package io.github.leanderk007.deepworld.build;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/**
 * {@code game/base/}: the game's sources exactly as Loom decompiled them (Loom's sources jars), and
 * {@code game/base-jars/}: the jars they were decompiled from. Runs only while the patched game is off
 * ({@code -PdeepworldGame=vanilla}), so Loom's jars are vanilla's.
 */
@DisableCachingByDefault(because = "copies local files")
public abstract class ExtractGameBaseTask extends DefaultTask {
	private static final Pattern JAR_NAME = Pattern.compile("^minecraft-([A-Za-z]+)-[0-9a-f]+-.*\\.jar$");

	/** Loom's processed (named) Minecraft jars of this configuration: common and clientOnly. */
	@Input
	public abstract ListProperty<String> getLoomJars();

	/** Whether the patched-game processor is active in this configuration (it must not be). */
	@Input
	public abstract Property<Boolean> getPatchedGameActive();

	@OutputDirectory
	public abstract DirectoryProperty getBaseDir();

	@OutputDirectory
	public abstract DirectoryProperty getBaseJarsDir();

	@TaskAction
	public void extract() {
		if (getPatchedGameActive().get()) {
			throw new GradleException("gameBase reads Loom's vanilla jars: run it with -PdeepworldGame=vanilla");
		}
		Path baseDir = getBaseDir().get().getAsFile().toPath();
		Path baseJarsDir = getBaseJarsDir().get().getAsFile().toPath();
		GameFiles.deleteTree(baseDir);
		GameFiles.deleteTree(baseJarsDir);
		Map<String, String> owner = new HashMap<>();
		StringBuilder info = new StringBuilder("# Where game/base came from (written by gameBase)\n");
		for (String jarPath : getLoomJars().get()) {
			Path jar = Path.of(jarPath);
			Matcher m = JAR_NAME.matcher(jar.getFileName().toString());
			if (!m.matches()) {
				throw new GradleException("unexpected Loom jar name: " + jar);
			}
			String env = m.group(1);
			Path sources = jar.resolveSibling(jar.getFileName().toString().replace(".jar", "-sources.jar"));
			// genSources decompiles the ".backup" copy and then writes line numbers into the jar itself.
			Path decompiled = jar.resolveSibling(jar.getFileName() + ".backup");
			if (!Files.exists(sources)) {
				throw new GradleException("no sources jar " + sources + ": run ./gradlew genSources -PdeepworldGame=vanilla");
			}
			if (!Files.exists(decompiled)) {
				decompiled = jar;
			}
			int count = unzipSources(sources, baseDir, env, owner);
			copy(decompiled, baseJarsDir.resolve(env + ".jar"));
			info.append(env).append(".sources=").append(sources.getFileName()).append(" sha256=").append(GameFiles.sha256(sources)).append('\n');
			info.append(env).append(".jar=").append(decompiled.getFileName()).append(" sha256=").append(GameFiles.sha256(decompiled)).append('\n');
			info.append(env).append(".files=").append(count).append('\n');
			getLogger().lifecycle("gameBase: {} source files from {}", count, sources.getFileName());
		}
		GameFiles.writeString(baseJarsDir.resolve("base-info.txt"), info.toString());
		// Which jar each source file belongs to: the game compiles in two passes, common then clientOnly,
		// so javac never holds the whole game at once (it would not fit beside Gradle on a 4 GB machine).
		Map<String, StringBuilder> lists = new TreeMap<>();
		new TreeMap<>(owner).forEach((path, env) -> lists.computeIfAbsent(env, k -> new StringBuilder()).append(path).append('\n'));
		lists.forEach((env, list) -> GameFiles.writeString(baseJarsDir.resolve(env + "-sources.txt"), list.toString()));
	}

	private static int unzipSources(Path sourcesJar, Path baseDir, String env, Map<String, String> owner) {
		int count = 0;
		try (ZipFile zip = new ZipFile(sourcesJar.toFile())) {
			List<? extends ZipEntry> entries = java.util.Collections.list((Enumeration<ZipEntry>) zip.entries());
			for (ZipEntry entry : new TreeMap<>(toMap(entries)).values()) {
				if (entry.isDirectory() || !entry.getName().endsWith(".java")) {
					continue;
				}
				String previous = owner.putIfAbsent(entry.getName(), env);
				if (previous != null) {
					throw new GradleException(entry.getName() + " is in both the " + previous + " and the " + env + " sources");
				}
				Path target = baseDir.resolve(entry.getName());
				Files.createDirectories(target.getParent());
				try (InputStream in = zip.getInputStream(entry)) {
					Files.copy(in, target);
				}
				count++;
			}
		} catch (IOException e) {
			throw new UncheckedIOException("cannot read " + sourcesJar, e);
		}
		return count;
	}

	private static Map<String, ZipEntry> toMap(List<? extends ZipEntry> entries) {
		Map<String, ZipEntry> map = new HashMap<>();
		for (ZipEntry e : entries) {
			map.put(e.getName(), e);
		}
		return map;
	}

	private static void copy(Path from, Path to) {
		try {
			Files.createDirectories(to.getParent());
			Files.copy(from, to, StandardCopyOption.REPLACE_EXISTING);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}
}
