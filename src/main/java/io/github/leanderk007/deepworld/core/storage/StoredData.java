/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.core.storage;

/**
 * The three kinds of world data DeepWorld stores per dimension. Each has one three-dimensionally
 * addressed folder for what belongs to a 16×16×16 section ({@link SectionStorage}); a section
 * exists there exactly when its slot in the region file header does. Only chunks also have 2D data,
 * what belongs to an X/Z as a whole ({@link ColumnStorage}).
 *
 * <table>
 *   <caption>Folders per kind (storage format 7)</caption>
 *   <tr><th>Kind</th><th>Per section</th><th>Per X/Z</th></tr>
 *   <tr><td>{@link #CHUNKS}</td><td>{@code region3d/}: everything of the cube</td><td>{@code columns/}: 2D data</td></tr>
 *   <tr><td>{@link #ENTITIES}</td><td>{@code entities3d/}: the entities in that section</td><td>none</td></tr>
 *   <tr><td>{@link #POI}</td><td>{@code poi3d/}: the points of interest in that section</td><td>none</td></tr>
 * </table>
 *
 * <p>SAVE: the folder names are part of the on-disk format. Plain Java, no Minecraft or loader
 * dependency.
 */
public enum StoredData {
	/** Chunks: everything of a cube per section, the 2D data per X/Z. */
	CHUNKS(SectionStorage.REGION_DIRECTORY, ColumnStorage.COLUMN_DIRECTORY, "chunks"),
	/** Entities, split by the section they are in. */
	ENTITIES("entities3d", null, "entities"),
	/** Points of interest, which the game already keeps per section. */
	POI("poi3d", null, "poi");

	private final String sectionDirectory;
	private final String columnDirectory;
	private final String label;

	StoredData(String sectionDirectory, String columnDirectory, String label) {
		this.sectionDirectory = sectionDirectory;
		this.columnDirectory = columnDirectory;
		this.label = label;
	}

	/** Folder, under the dimension folder, of the section-addressed files. */
	public String sectionDirectory() {
		return sectionDirectory;
	}

	/** Folder, under the dimension folder, of the 2D files; {@code null} for a kind without 2D data. */
	public String columnDirectory() {
		return columnDirectory;
	}

	/** Whether this kind has 2D data per X/Z beside its sections. */
	public boolean hasColumnData() {
		return columnDirectory != null;
	}

	/** A short word for messages and thread names. */
	public String label() {
		return label;
	}
}
