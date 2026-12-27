/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.core.world;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * A plain-text note in the world folder for whoever looks into it without the mod at hand: what
 * the folders are, and why the world must not be opened without DeepWorld.
 *
 * <p>Written once, when missing; never read by DeepWorld. Loader-independent.
 */
public final class WorldNote {

	public static final String FILE_NAME = "DEEPWORLD-README.txt";

	static final String TEXT = """
			This is a DeepWorld world.

			DeepWorld is a mod for Minecraft (Fabric) that loads and saves the world in
			16x16x16 sections instead of full-height columns. This world's data is not in
			the game's own "region", "entities" and "poi" folders but in DeepWorld's:

			  region3d/, columns/            blocks, section by section, and the
			                                 2D data of each X/Z
			  entities3d/                    entities, section by section
			  poi3d/                         points of interest, section by section
			  deepworld.json                 marks the world as a DeepWorld world;
			                                 do not delete it

			Minecraft without DeepWorld cannot read that data and does not refuse the
			world: it would generate new terrain next to it and save the player there.
			Open this world only with DeepWorld installed, in the version that created it
			or a newer one with the same storage format (7). A world saved by an
			earlier DeepWorld version, with an older storage format, is refused:
			open it with the version that saved it.
			""".replace("\t", "");

	private WorldNote() {
	}

	/**
	 * Writes the note if the world folder has none.
	 *
	 * @return whether it was written
	 */
	public static boolean ensure(Path worldRoot) throws IOException {
		Path file = worldRoot.resolve(FILE_NAME);
		if (Files.exists(file) || !Files.isDirectory(worldRoot)) {
			return false;
		}
		Files.write(file, TEXT.getBytes(StandardCharsets.UTF_8));
		return true;
	}
}
