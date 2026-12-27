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
import java.util.ArrayList;
import java.util.List;
import java.util.SortedMap;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.tasks.IgnoreEmptyDirectories;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/**
 * {@code game/src/} = {@code game/base/} with every {@code patches/**}{@code /*.patch} applied strictly.
 *
 * <p>Refuses to overwrite {@code game/src/} while it holds edits that are not in {@code patches/} yet
 * (run {@code makeGamePatches} first, or delete {@code game/src/} to drop them).
 */
@DisableCachingByDefault(because = "local source tree")
public abstract class ApplyGamePatchesTask extends DefaultTask {
	static final String PATCH_SUFFIX = ".patch";

	@InputDirectory
	@PathSensitive(PathSensitivity.RELATIVE)
	@IgnoreEmptyDirectories
	public abstract DirectoryProperty getBaseDir();

	@InputFiles
	@PathSensitive(PathSensitivity.RELATIVE)
	@IgnoreEmptyDirectories
	public abstract DirectoryProperty getPatchesDir();

	@OutputDirectory
	public abstract DirectoryProperty getSrcDir();

	/** Where the manifests of what was last written live ({@code game/build/state}). */
	@Internal
	public abstract DirectoryProperty getStateDir();

	@TaskAction
	public void apply() {
		Path base = getBaseDir().get().getAsFile().toPath();
		Path patches = getPatchesDir().get().getAsFile().toPath();
		Path src = getSrcDir().get().getAsFile().toPath();
		Path state = getStateDir().get().getAsFile().toPath();

		refuseUnsavedEdits(src, state);
		GameFiles.deleteTree(src);
		copyTree(base, src);
		int applied = applyAll(patches, src);
		GameFiles.writeManifest(state.resolve("src-manifest.txt"), GameFiles.manifest(src));
		GameFiles.writeManifest(state.resolve("patches-manifest.txt"), GameFiles.manifest(patches));
		getLogger().lifecycle("gamePatch: {} patches applied to game/src", applied);
	}

	static int applyAll(Path patches, Path src) {
		int applied = 0;
		for (String rel : GameFiles.listFiles(patches, PATCH_SUFFIX)) {
			String target = rel.substring(0, rel.length() - PATCH_SUFFIX.length());
			Path file = src.resolve(target);
			String original = Files.exists(file) ? GameFiles.readString(file) : null;
			UnifiedDiff.Result result = UnifiedDiff.apply(original, GameFiles.readString(patches.resolve(rel)), rel);
			try {
				if (result.deleted()) {
					Files.delete(file);
				} else {
					GameFiles.writeString(file, result.text());
				}
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
			applied++;
		}
		return applied;
	}

	static void refuseUnsavedEdits(Path src, Path state) {
		if (!Files.exists(src) || GameFiles.listFiles(src, "").isEmpty()) {
			return;
		}
		Path manifestFile = state.resolve("src-manifest.txt");
		if (!Files.exists(manifestFile)) {
			throw new GradleException("game/src exists but was not written by gamePatch; move it away or delete it");
		}
		SortedMap<String, String> written = GameFiles.readManifest(manifestFile);
		SortedMap<String, String> now = GameFiles.manifest(src);
		List<String> edited = new ArrayList<>();
		for (String path : now.keySet()) {
			if (!now.get(path).equals(written.get(path))) {
				edited.add(path);
			}
		}
		for (String path : written.keySet()) {
			if (!now.containsKey(path)) {
				edited.add(path + " (deleted)");
			}
		}
		if (!edited.isEmpty()) {
			throw new GradleException("game/src has " + edited.size() + " edited file(s) not in patches/ yet, e.g. "
					+ edited.subList(0, Math.min(5, edited.size()))
					+ ".\nRun ./gradlew makeGamePatches to keep them, or delete game/src to drop them.");
		}
	}

	private static void copyTree(Path from, Path to) {
		for (String rel : GameFiles.listFiles(from, "")) {
			try {
				Path target = to.resolve(rel);
				Files.createDirectories(target.getParent());
				Files.copy(from.resolve(rel), target);
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		}
	}
}
