/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.core.coord;

import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Three whole coordinates of the key's range in one {@code long}, for the running game only
 * (Goal 5).
 *
 * <p>The game keys maps, sets and queues by positions packed into a {@code long}: a block position
 * (26/26/12 bits), a section position (22/22/20) and a chunk position (32/32). The key's range needs
 * 39/39/37 bits for a block, so no fixed layout fits. Instead, space is cut into regions of
 * 2<sup>bits</sup> per axis, each region that is ever packed gets a small number, and a packed
 * position is that number followed by the position inside the region. Two positions are equal
 * exactly when their {@code long}s are, as before, and stepping to a neighbour stays arithmetic on
 * the {@code long} unless it leaves the region.
 *
 * <p><b>A packed position means nothing outside the process that made it.</b> The numbers are given
 * in the order regions are first seen, starting from a number drawn at random when the table is
 * made, so that a {@code long} that was saved or sent by mistake does not unpack to a wrong position
 * later but fails ({@link IllegalStateException}). Whatever is saved or sent carries the three
 * coordinates themselves.
 *
 * <p>Regions are never given up: a table holds at most {@value #MAX_REGIONS} (about 120 bytes each),
 * which a player crossing a new region every few thousand blocks does not reach in years; if it is
 * reached, packing fails with a message rather than reuse a number that may still be in a map.
 *
 * <p>Thread-safe; unpacking, and packing inside a region packed lately, take no lock.
 */
public final class PackedPositions {

	/** Bits of the region number; one value short of all ones is never given, so no packed position is {@code Long.MAX_VALUE} or negative. */
	public static final int REGION_BITS = 21;
	/** The most regions one table holds. */
	public static final int MAX_REGIONS = (1 << REGION_BITS) - 2;

	private static final int CACHE_SIZE = 256;

	private final String what;
	private final int bitsX;
	private final int bitsY;
	private final int bitsZ;
	private final int shiftX;
	private final int shiftZ;
	private final long maskX;
	private final long maskY;
	private final long maskZ;
	private final int regionShift;
	private final int firstNumber;

	private record Region(long x, long y, long z) {
	}

	/** A region and its number, published safely through final fields. */
	private static final class Known {
		final long x;
		final long y;
		final long z;
		final int number;

		Known(long x, long y, long z, int number) {
			this.x = x;
			this.y = y;
			this.z = z;
			this.number = number;
		}
	}

	private final ConcurrentHashMap<Region, Known> byRegion = new ConcurrentHashMap<>();
	/** By order of issue ({@link #index}): the region's lowest coordinates, or {@code null} for a number never given. Replaced when it grows. */
	private volatile Known[] byNumber = new Known[64];
	private int given;
	/**
	 * Regions packed lately, by {@link #pack}'s slot, shared by all threads without a lock: a {@link Known} never changes and
	 * its fields are final, so whichever one a thread reads here is whole, and it is used only if it is the region asked for.
	 */
	private final Known[] recent = new Known[CACHE_SIZE];

	/**
	 * @param what  what is packed, for messages
	 * @param bitsX bits of the position inside a region on X; likewise {@code bitsY} (may be 0, for a
	 *              position without a Y) and {@code bitsZ}; together with {@link #REGION_BITS} at most 63
	 */
	public PackedPositions(String what, int bitsX, int bitsY, int bitsZ) {
		if (bitsX < 1 || bitsZ < 1 || bitsY < 0 || bitsX + bitsY + bitsZ + REGION_BITS > 63) {
			throw new IllegalArgumentException(bitsX + "/" + bitsY + "/" + bitsZ + " bits do not fit beside " + REGION_BITS);
		}
		this.what = what;
		this.bitsX = bitsX;
		this.bitsY = bitsY;
		this.bitsZ = bitsZ;
		// Y lowest, then Z, then X, then the region: the layout of the game's own packed block position.
		this.shiftZ = bitsY;
		this.shiftX = bitsY + bitsZ;
		this.regionShift = bitsX + bitsY + bitsZ;
		this.maskX = (1L << bitsX) - 1;
		this.maskY = (1L << bitsY) - 1;
		this.maskZ = (1L << bitsZ) - 1;
		this.firstNumber = ThreadLocalRandom.current().nextInt(MAX_REGIONS);
	}

	/** Packs a position. Any {@code long} coordinates can be packed. */
	public long pack(long x, long y, long z) {
		return pack(x, y, z, true);
	}

	/**
	 * Packs a position whose region already has a number, or gives -1 without numbering one: for a lookup
	 * that only asks whether something is there, since nothing can be keyed by a region never packed.
	 */
	public long packIfKnown(long x, long y, long z) {
		return pack(x, y, z, false);
	}

	private long pack(long x, long y, long z, boolean number) {
		long regionX = x >> bitsX;
		long regionY = bitsY == 0 ? 0 : y >> bitsY;
		long regionZ = z >> bitsZ;
		Known[] cache = recent;
		int slot = (int) (regionX * 31 + regionY * 17 + regionZ) & (CACHE_SIZE - 1);
		Known known = cache[slot];
		if (known == null || known.x != regionX || known.y != regionY || known.z != regionZ) {
			known = byRegion.get(new Region(regionX, regionY, regionZ));
			if (known == null) {
				if (!number) {
					return -1;
				}
				known = add(regionX, regionY, regionZ);
			}
			cache[slot] = known;
		}
		return (long) known.number << regionShift | (x & maskX) << shiftX | (z & maskZ) << shiftZ | y & maskY;
	}

	/** Where a number sits in {@link #byNumber}: its order of issue, so the table starts small whatever the first number. */
	private int index(int number) {
		return (number - firstNumber + MAX_REGIONS) % MAX_REGIONS;
	}

	private synchronized Known add(long regionX, long regionY, long regionZ) {
		Region region = new Region(regionX, regionY, regionZ);
		Known known = byRegion.get(region);
		if (known != null) {
			return known;
		}
		if (given >= MAX_REGIONS) {
			throw new IllegalStateException("DeepWorld: this session has touched " + MAX_REGIONS + " regions of " + what
					+ " positions, the most it can number; restart the game to go on");
		}
		int number = (firstNumber + given) % MAX_REGIONS;
		given++;
		known = new Known(regionX, regionY, regionZ, number);
		Known[] table = byNumber;
		int index = given - 1;
		if (index >= table.length) {
			table = Arrays.copyOf(table, Math.min(MAX_REGIONS, table.length * 2));
		}
		table[index] = known;
		byNumber = table; // published before the region can be found
		byRegion.put(region, known);
		return known;
	}

	private Known known(long packed) {
		int number = (int) (packed >>> regionShift);
		Known[] table = byNumber;
		int index = number < MAX_REGIONS ? index(number) : table.length;
		Known known = packed >= 0 && index < table.length ? table[index] : null;
		if (known == null) {
			throw new IllegalStateException("DeepWorld: " + Long.toHexString(packed) + " is not a packed " + what
					+ " position of this session (a packed position was kept across a restart, or is not one)");
		}
		return known;
	}

	/** The X of a packed position. */
	public long x(long packed) {
		return known(packed).x << bitsX | packed >>> shiftX & maskX;
	}

	/** The Y of a packed position (0 for a layout without Y). */
	public long y(long packed) {
		return bitsY == 0 ? 0 : known(packed).y << bitsY | packed & maskY;
	}

	/** The Z of a packed position. */
	public long z(long packed) {
		return known(packed).z << bitsZ | packed >>> shiftZ & maskZ;
	}

	/** The packed position {@code dx}, {@code dy}, {@code dz} away. */
	public long offset(long packed, long dx, long dy, long dz) {
		long localX = (packed >>> shiftX & maskX) + dx;
		long localY = (packed & maskY) + dy;
		long localZ = (packed >>> shiftZ & maskZ) + dz;
		if ((localX & ~maskX) == 0 && (localZ & ~maskZ) == 0 && (bitsY == 0 ? dy == 0 : (localY & ~maskY) == 0)) {
			// Still in the region: the region's number stays.
			return packed >>> regionShift << regionShift | localX << shiftX | localZ << shiftZ | localY;
		}
		Known known = known(packed);
		return pack((known.x << bitsX) + localX, bitsY == 0 ? 0 : (known.y << bitsY) + localY, (known.z << bitsZ) + localZ);
	}

	/** The packed position with the same X and Z and Y 0: what the game keys a column of sections by. */
	public long atZeroY(long packed) {
		Known known = known(packed);
		if (known.y == 0) {
			return packed & ~maskY;
		}
		return pack(known.x << bitsX | packed >>> shiftX & maskX, 0, known.z << bitsZ | packed >>> shiftZ & maskZ);
	}

	/** Whether {@code packed} is a position this table packed. */
	public boolean isPacked(long packed) {
		int number = (int) (packed >>> regionShift);
		Known[] table = byNumber;
		int index = number < MAX_REGIONS ? index(number) : table.length;
		return packed >= 0 && index < table.length && table[index] != null;
	}

	/** How many regions this table has numbered. */
	public synchronized int regions() {
		return given;
	}
}
