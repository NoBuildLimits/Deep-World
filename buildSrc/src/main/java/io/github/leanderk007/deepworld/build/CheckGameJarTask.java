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
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/**
 * The guard: the mod is never built against a stale game. Fails when there is no game jar, when any
 * file in {@code patches/} is newer than it, or when Loom was configured with another game jar than the
 * one on disk now (built later in the same invocation).
 */
@DisableCachingByDefault(because = "a check")
public abstract class CheckGameJarTask extends DefaultTask {
	/** The SHA-256 Loom's processor was configured with; empty when the patched game is off. */
	@Input
	public abstract Property<String> getConfiguredSha();

	@Internal
	public abstract RegularFileProperty getGameJar();

	@Internal
	public abstract DirectoryProperty getPatchesDir();

	@TaskAction
	public void check() {
		Path jar = getGameJar().get().getAsFile().toPath();
		Path patches = getPatchesDir().get().getAsFile().toPath();
		String fix = "\nBuild it: ./gradlew gameJar (first time: ./gradlew genSources gameBase -PdeepworldGame=vanilla && ./gradlew gameJar)";
		if (!Files.exists(jar)) {
			throw new GradleException("no game jar (" + jar + ")." + fix);
		}
		try {
			long jarTime = Files.getLastModifiedTime(jar).toMillis();
			for (String rel : GameFiles.listFiles(patches, "")) {
				if (Files.getLastModifiedTime(patches.resolve(rel)).toMillis() > jarTime) {
					throw new GradleException("the game jar is older than patches/" + rel + "." + fix);
				}
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		String configured = getConfiguredSha().get();
		if (configured.isEmpty()) {
			throw new GradleException("Loom was configured without the patched game, but a game jar exists; run the build again.");
		}
		if (!configured.equals(GameFiles.sha256(jar))) {
			throw new GradleException("Loom was configured with an older game jar than the one on disk (built in this run?); run the build again.");
		}
	}
}
