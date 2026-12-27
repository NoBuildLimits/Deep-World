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

import io.github.leanderk007.deepworld.core.coord.DeepPos;

/**
 * How far a dimension reaches down and up, in 16×16×16 sections: the lowest
 * and the highest section Y, both inclusive, as {@code long}s.
 *
 * <p>This is the one place DeepWorld's own types learn their vertical bounds
 * from. None of them reads vanilla's {@code LevelHeightAccessor},
 * {@code DimensionType} or a section count directly; each takes an extent
 * (the second scaling rule of DW-047). Every level's height is the key's range,
 * so an extent built from a level's own bounds is {@link #KEY}; the band
 * (vanilla's height) is a separate extent, found by {@code getGeneratedRange()}.
 *
 * <p>Section Y is block Y divided by 16, rounded down ({@code blockY >> 4}).
 * Every count of sections is a {@code long}: the key's extent holds 2^33 of
 * them, more than an {@code int} can count. Nothing here enumerates the
 * sections of an extent: at the key's size that is not a loop anyone can run.
 *
 * <p>Plain Java, no Minecraft or loader dependency. Immutable and thread-safe.
 *
 * @param minSectionY lowest section Y, inclusive
 * @param maxSectionY highest section Y, inclusive; not below {@code minSectionY}
 */
public record VerticalExtent(long minSectionY, long maxSectionY) {

	/** Blocks along each edge of a section. */
	public static final int SECTION_SIZE = 16;

	/** {@code log2(SECTION_SIZE)}: block Y to section Y is a shift by this much. */
	public static final int SECTION_SHIFT = 4;

	/** Lowest section Y the key can address: −2^32 (block Y −68 719 476 736). */
	public static final long KEY_MIN_SECTION_Y = DeepPos.MIN_VERTICAL >> SECTION_SHIFT;

	/** Highest section Y the key can address: 2^32 − 1 (block Y 68 719 476 735). */
	public static final long KEY_MAX_SECTION_Y = DeepPos.MAX_VERTICAL >> SECTION_SHIFT;

	/** The key's whole vertical range: the extent of every level's own height. */
	public static final VerticalExtent KEY = new VerticalExtent(KEY_MIN_SECTION_Y, KEY_MAX_SECTION_Y);

	/**
	 * @throws IllegalArgumentException if {@code minSectionY > maxSectionY}, or
	 *         either lies outside what the key can address
	 */
	public VerticalExtent {
		if (minSectionY > maxSectionY) {
			throw new IllegalArgumentException(
					"min section Y " + minSectionY + " is above max section Y " + maxSectionY);
		}
		if (minSectionY < KEY_MIN_SECTION_Y || maxSectionY > KEY_MAX_SECTION_Y) {
			throw new IllegalArgumentException("section Y " + minSectionY + " to " + maxSectionY
					+ " is outside the key (" + KEY_MIN_SECTION_Y + " to " + KEY_MAX_SECTION_Y + ")");
		}
	}

	/** The extent from {@code minSectionY} to {@code maxSectionY}, both inclusive. */
	public static VerticalExtent ofSections(long minSectionY, long maxSectionY) {
		return new VerticalExtent(minSectionY, maxSectionY);
	}

	/**
	 * The extent covering block Y {@code minBlockY} to {@code maxBlockY}, both
	 * inclusive, which must start and end on section boundaries.
	 *
	 * @throws IllegalArgumentException if they do not, or lie outside the key
	 */
	public static VerticalExtent ofBlocks(long minBlockY, long maxBlockY) {
		if ((minBlockY & (SECTION_SIZE - 1)) != 0 || ((maxBlockY + 1) & (SECTION_SIZE - 1)) != 0) {
			throw new IllegalArgumentException(
					"block Y " + minBlockY + " to " + maxBlockY + " does not start and end on section boundaries");
		}
		return new VerticalExtent(sectionOf(minBlockY), sectionOf(maxBlockY));
	}

	/** The section Y holding block Y {@code blockY}: {@code blockY >> 4}, rounded down for negative Y. */
	public static long sectionOf(long blockY) {
		return blockY >> SECTION_SHIFT;
	}

	/** The block Y of the lowest layer of section {@code sectionY}. */
	public static long bottomBlockOf(long sectionY) {
		return sectionY << SECTION_SHIFT;
	}

	/** Number of sections in this extent; up to 2^33, so a {@code long}. */
	public long sectionCount() {
		return maxSectionY - minSectionY + 1;
	}

	/** Lowest block Y inside this extent. */
	public long minBlockY() {
		return bottomBlockOf(minSectionY);
	}

	/** Highest block Y inside this extent. */
	public long maxBlockY() {
		return bottomBlockOf(maxSectionY) + SECTION_SIZE - 1;
	}

	/** True if section {@code sectionY} lies inside this extent. */
	public boolean containsSection(long sectionY) {
		return sectionY >= minSectionY && sectionY <= maxSectionY;
	}

	/** True if block {@code blockY} lies inside this extent. */
	public boolean containsBlock(long blockY) {
		return containsSection(sectionOf(blockY));
	}

	/** True if every section of {@code other} lies inside this extent. */
	public boolean contains(VerticalExtent other) {
		return other.minSectionY >= minSectionY && other.maxSectionY <= maxSectionY;
	}

	/**
	 * Returns {@code sectionY} if it lies inside this extent.
	 *
	 * @throws IllegalArgumentException if it does not
	 */
	public long requireSection(long sectionY) {
		if (!containsSection(sectionY)) {
			throw new IllegalArgumentException("section Y " + sectionY + " is outside " + this);
		}
		return sectionY;
	}

	/** The section of this extent nearest to {@code sectionY}. */
	public long clampSection(long sectionY) {
		return Math.max(minSectionY, Math.min(maxSectionY, sectionY));
	}

	@Override
	public String toString() {
		return "VerticalExtent[sections " + minSectionY + " to " + maxSectionY + "]";
	}
}
