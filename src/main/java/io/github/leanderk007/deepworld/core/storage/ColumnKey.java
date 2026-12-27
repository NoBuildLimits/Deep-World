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

import io.github.leanderk007.deepworld.core.coord.DeepPos;

/**
 * Address of one 16×16 column payload, in column coordinates ({@code blockX >> 4},
 * {@code blockZ >> 4}, the same grid as vanilla chunk coordinates). Columns are
 * grouped 64×64 per {@code .dwr} file ({@link Region}), addressed in two dimensions.
 *
 * <p>The addressable range follows {@link DeepPos}'s horizontal limits, divided by 16.
 * Plain Java, no Minecraft or loader dependency.
 */
public record ColumnKey(long cx, long cz) {

	/** Blocks per column side. */
	public static final int COLUMN_SIZE = 16;

	/** Columns per column-file side. */
	public static final int COLUMNS_PER_REGION_AXIS = 64;

	/** Column entries in one file: 64×64 = 4096, the same slot count as a section file. */
	public static final int ENTRIES_PER_REGION = COLUMNS_PER_REGION_AXIS * COLUMNS_PER_REGION_AXIS;

	/** Smallest addressable column coordinate on X or Z. */
	public static final long MIN_COORDINATE = Math.floorDiv(DeepPos.MIN_HORIZONTAL, COLUMN_SIZE);

	/** Largest addressable column coordinate on X or Z. */
	public static final long MAX_COORDINATE = Math.floorDiv(DeepPos.MAX_HORIZONTAL, COLUMN_SIZE);

	public ColumnKey {
		check("cx", cx);
		check("cz", cz);
	}

	/** The column containing the block column at {@code pos}. */
	public static ColumnKey of(DeepPos pos) {
		return new ColumnKey(Math.floorDiv(pos.x(), COLUMN_SIZE), Math.floorDiv(pos.z(), COLUMN_SIZE));
	}

	/** The column file that holds this column. */
	public Region region() {
		return new Region(
				Math.floorDiv(cx, COLUMNS_PER_REGION_AXIS),
				Math.floorDiv(cz, COLUMNS_PER_REGION_AXIS));
	}

	/** The in-file index (0–4095), with X most significant: {@code localX*64 + localZ}. */
	public int index() {
		return (int) (Math.floorMod(cx, COLUMNS_PER_REGION_AXIS) * COLUMNS_PER_REGION_AXIS
				+ Math.floorMod(cz, COLUMNS_PER_REGION_AXIS));
	}

	private static void check(String axis, long value) {
		if (value < MIN_COORDINATE || value > MAX_COORDINATE) {
			throw new IllegalArgumentException(
					axis + " out of range: " + value + " (allowed " + MIN_COORDINATE + " to " + MAX_COORDINATE + ")");
		}
	}

	/** Coordinates of a column file: {@code c.<cx>.<cz>}. */
	public record Region(long rx, long rz) {
		@Override
		public String toString() {
			return "c." + rx + "." + rz;
		}
	}

	@Override
	public String toString() {
		return "column." + cx + "." + cz;
	}
}
