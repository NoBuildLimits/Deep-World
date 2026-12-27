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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeSet;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/**
 * Writes {@code patches/} from {@code game/src/} against {@code game/base/}: one unified diff (3 lines
 * of context, {@code git diff --no-index}) per changed file, at the file's path plus {@code .patch}.
 * Patches of files that no longer differ are removed; other files in {@code patches/} are kept.
 * The result is checked: base + the written patches must give {@code game/src/} byte for byte.
 */
@DisableCachingByDefault(because = "writes into the source tree")
public abstract class MakeGamePatchesTask extends DefaultTask {
	@Internal
	public abstract DirectoryProperty getBaseDir();

	@Internal
	public abstract DirectoryProperty getSrcDir();

	@Internal
	public abstract DirectoryProperty getPatchesDir();

	@Internal
	public abstract DirectoryProperty getStateDir();

	@TaskAction
	public void make() {
		Path base = getBaseDir().get().getAsFile().toPath();
		Path src = getSrcDir().get().getAsFile().toPath();
		Path patches = getPatchesDir().get().getAsFile().toPath();
		Path state = getStateDir().get().getAsFile().toPath();
		if (!Files.isDirectory(src)) {
			throw new GradleException("no game/src: run ./gradlew gamePatch first");
		}
		SortedMap<String, String> patchesNow = GameFiles.manifest(patches);
		if (!patchesNow.equals(GameFiles.readManifest(state.resolve("patches-manifest.txt")))) {
			throw new GradleException("patches/ changed since gamePatch wrote game/src (a pull or a manual edit?); "
					+ "writing patches now would undo that. Save your game/src edits elsewhere, run gamePatch, re-apply them.");
		}

		TreeSet<String> all = new TreeSet<>(GameFiles.listFiles(base, ""));
		all.addAll(GameFiles.listFiles(src, ""));
		TreeSet<String> wanted = new TreeSet<>();
		int written = 0;
		for (String rel : all) {
			Path a = base.resolve(rel);
			Path b = src.resolve(rel);
			if (Files.exists(a) && Files.exists(b) && sameBytes(a, b)) {
				continue;
			}
			String patchName = rel + ApplyGamePatchesTask.PATCH_SUFFIX;
			wanted.add(patchName);
			String diff = diff(a, b, rel);
			Path patchFile = patches.resolve(patchName);
			if (!Files.exists(patchFile) || !GameFiles.readString(patchFile).equals(diff)) {
				GameFiles.writeString(patchFile, diff);
				written++;
			}
		}
		int removed = 0;
		for (String rel : GameFiles.listFiles(patches, ApplyGamePatchesTask.PATCH_SUFFIX)) {
			if (!wanted.contains(rel)) {
				try {
					Files.delete(patches.resolve(rel));
				} catch (IOException e) {
					throw new UncheckedIOException(e);
				}
				removed++;
			}
		}
		deleteEmptyDirectories(patches);

		// Round trip: base + patches must be game/src exactly.
		Path check = state.resolve("roundtrip");
		GameFiles.deleteTree(check);
		for (String rel : GameFiles.listFiles(base, "")) {
			try {
				Path target = check.resolve(rel);
				Files.createDirectories(target.getParent());
				Files.copy(base.resolve(rel), target);
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		}
		ApplyGamePatchesTask.applyAll(patches, check);
		SortedMap<String, String> srcManifest = GameFiles.manifest(src);
		if (!GameFiles.manifest(check).equals(srcManifest)) {
			throw new GradleException("the written patches do not reproduce game/src (see " + check + ")");
		}
		GameFiles.deleteTree(check);
		GameFiles.writeManifest(state.resolve("src-manifest.txt"), srcManifest);
		GameFiles.writeManifest(state.resolve("patches-manifest.txt"), GameFiles.manifest(patches));
		getLogger().lifecycle("makeGamePatches: {} patches ({} written, {} removed)", wanted.size(), written, removed);
	}

	private static boolean sameBytes(Path a, Path b) {
		try {
			return Files.size(a) == Files.size(b) && Arrays.equals(Files.readAllBytes(a), Files.readAllBytes(b));
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** {@code git diff --no-index} of the two files, with a/ b/ headers relative to the source root. */
	private static String diff(Path a, Path b, String rel) {
		String left = Files.exists(a) ? a.toString() : UnifiedDiff.DEV_NULL;
		String right = Files.exists(b) ? b.toString() : UnifiedDiff.DEV_NULL;
		List<String> command = List.of("git", "-c", "core.autocrlf=false", "-c", "diff.noprefix=false", "diff", "--no-index",
				"--no-color", "--no-ext-diff", "--no-textconv", "--diff-algorithm=myers", "-U3", "--", left, right);
		String out;
		int exit;
		try {
			Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
			out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
			exit = process.waitFor();
		} catch (IOException e) {
			throw new UncheckedIOException("cannot run git", e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new GradleException("interrupted", e);
		}
		if (exit != 1) {
			throw new GradleException("git diff of " + rel + " exited with " + exit + ":\n" + out);
		}
		List<String> lines = new ArrayList<>(List.of(out.split("\n", -1)));
		int header = 0;
		while (header < lines.size() && !lines.get(header).startsWith("--- ")) {
			header++;
		}
		if (header + 1 >= lines.size()) {
			throw new GradleException("unexpected git diff output for " + rel + ":\n" + out);
		}
		StringBuilder sb = new StringBuilder();
		sb.append("--- ").append(Files.exists(a) ? "a/" + rel : UnifiedDiff.DEV_NULL).append('\n');
		sb.append("+++ ").append(Files.exists(b) ? "b/" + rel : UnifiedDiff.DEV_NULL).append('\n');
		sb.append(String.join("\n", lines.subList(header + 2, lines.size())));
		return sb.toString();
	}

	private static void deleteEmptyDirectories(Path root) {
		try (var walk = Files.walk(root)) {
			for (Path dir : walk.filter(Files::isDirectory).sorted((x, y) -> y.getNameCount() - x.getNameCount()).toList()) {
				if (!dir.equals(root)) {
					try (var entries = Files.list(dir)) {
						if (entries.findAny().isEmpty()) {
							Files.delete(dir);
						}
					}
				}
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}
}
