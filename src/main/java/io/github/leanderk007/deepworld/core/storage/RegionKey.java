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
 * Coordinates of a region file: {@code r.<rx>.<ry>.<rz>}, 16×16×16 sections
 * (256³ blocks) per file.
 *
 * <p>Plain Java, no Minecraft or loader dependency.
 */
public record RegionKey(long rx, long ry, long rz) {

	/** Blocks per section side. */
	public static final int SECTION_SIZE = 16;

	/** Sections per region side; also the number of region files an axis is split into above the section grid. */
	public static final int SECTIONS_PER_REGION_AXIS = 16;

	/** Blocks per region side. */
	public static final int BLOCKS_PER_REGION_AXIS = SECTION_SIZE * SECTIONS_PER_REGION_AXIS;

	/** Section entries in one region file: 16×16×16. */
	public static final int ENTRIES_PER_REGION =
			SECTIONS_PER_REGION_AXIS * SECTIONS_PER_REGION_AXIS * SECTIONS_PER_REGION_AXIS;

	/** The region file that holds {@code pos}'s section. */
	public static RegionKey of(DeepPos pos) {
		return new RegionKey(
				Math.floorDiv(pos.x(), BLOCKS_PER_REGION_AXIS),
				Math.floorDiv(pos.y(), BLOCKS_PER_REGION_AXIS),
				Math.floorDiv(pos.z(), BLOCKS_PER_REGION_AXIS));
	}

	/**
	 * The in-file index (0–4095) of {@code pos}'s section within its region
	 * file, with X most significant and Z least: {@code localX*256 + localY*16 + localZ}.
	 */
	public static int indexOf(DeepPos pos) {
		long localX = localSectionCoordinate(pos.x());
		long localY = localSectionCoordinate(pos.y());
		long localZ = localSectionCoordinate(pos.z());

		return (int) (localX * SECTIONS_PER_REGION_AXIS * SECTIONS_PER_REGION_AXIS
				+ localY * SECTIONS_PER_REGION_AXIS
				+ localZ);
	}

	/** A block coordinate's section index (0–15) within its region, on one axis. */
	private static long localSectionCoordinate(long blockCoordinate) {
		return Math.floorMod(Math.floorDiv(blockCoordinate, SECTION_SIZE), SECTIONS_PER_REGION_AXIS);
	}

	@Override
	public String toString() {
		return "r." + rx + "." + ry + "." + rz;
	}
}
