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

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeSet;
import java.util.stream.Stream;

import javax.inject.Inject;

import org.gradle.api.logging.Logger;
import org.gradle.api.logging.Logging;

import net.fabricmc.loom.api.processor.MinecraftJarProcessor;
import net.fabricmc.loom.api.processor.ProcessorContext;
import net.fabricmc.loom.api.processor.SpecContext;

/**
 * Loom jar processor: puts the recompiled game ({@code game/build/deepworld-game.jar}) into Loom's
 * Minecraft jars. Registered before Loom's own processors, so it receives Mojang's jar and Loom then
 * applies interface injection, access wideners and the annotation remap to the recompiled classes, as
 * it would to Mojang's. Those are idempotent (the base sources were decompiled after them, so the
 * recompiled classes already carry them): Loom adds an interface only if absent
 * ({@code InterfaceInjectionProcessor}: a {@code LinkedHashSet}, and a signature {@code indexOf} check).
 *
 * <p>For each top-level class of the game jar that the processed jar has (common or clientOnly), every
 * class file of that top-level class is replaced by the recompiled ones; classes listed in
 * {@code not-recompiled.txt} are not in the game jar and stay Mojang's. The spec is the game jar's
 * SHA-256, so Loom's jar name changes whenever the game jar does.
 */
public abstract class PatchedGameProcessor implements MinecraftJarProcessor<PatchedGameProcessor.Spec> {
	private static final Logger LOGGER = Logging.getLogger(PatchedGameProcessor.class);

	private final String name;
	private final File gameJar;
	private final String sha256;

	@Inject
	public PatchedGameProcessor(String name, File gameJar, String sha256) {
		this.name = name;
		this.gameJar = gameJar;
		this.sha256 = sha256;
	}

	@Override
	public String getName() {
		return name;
	}

	@Override
	public Spec buildSpec(SpecContext context) {
		return new Spec(sha256);
	}

	@Override
	public void processJar(Path jar, Spec spec, ProcessorContext context) throws IOException {
		Path game = gameJar.toPath();
		if (!Files.exists(game)) {
			throw new IOException("the game jar " + game + " is missing: run ./gradlew gameJar");
		}
		String actual = GameFiles.sha256(game);
		if (!actual.equals(spec.sha256())) {
			throw new IOException("the game jar changed since this build was configured; run the build again");
		}
		SortedMap<String, byte[]> recompiled = GameFiles.readClasses(game);
		Set<String> recompiledTop = new TreeSet<>();
		recompiled.keySet().forEach(e -> recompiledTop.add(GameFiles.topLevel(e)));

		int removed = 0;
		int added = 0;
		try (FileSystem fs = FileSystems.newFileSystem(URI.create("jar:" + jar.toUri()), Map.of())) {
			Set<String> here = new TreeSet<>();
			List<Path> toDelete = new ArrayList<>();
			Path root = fs.getPath("/");
			try (Stream<Path> walk = Files.walk(root)) {
				for (Path p : walk.filter(Files::isRegularFile).toList()) {
					String entry = root.relativize(p).toString();
					if (entry.endsWith(".class")) {
						String top = GameFiles.topLevel(entry);
						if (recompiledTop.contains(top)) {
							here.add(top);
							toDelete.add(p);
						}
					}
				}
			}
			for (Path p : toDelete) {
				Files.delete(p);
				removed++;
			}
			for (Map.Entry<String, byte[]> e : recompiled.entrySet()) {
				if (here.contains(GameFiles.topLevel(e.getKey()))) {
					Path target = fs.getPath("/" + e.getKey());
					if (target.getParent() != null) {
						Files.createDirectories(target.getParent());
					}
					Files.write(target, e.getValue());
					added++;
				}
			}
		}
		LOGGER.lifecycle("DeepWorld patched game: {} — {} Mojang class files replaced by {} recompiled ones", jar.getFileName(), removed, added);
	}

	/** The game jar's SHA-256: Loom keys its processed jar on this spec's hash code. */
	public record Spec(String sha256) implements MinecraftJarProcessor.Spec {
	}
}
