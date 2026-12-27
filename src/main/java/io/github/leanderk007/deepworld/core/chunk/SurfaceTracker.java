/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.core.chunk;

import io.github.leanderk007.deepworld.core.world.VerticalExtent;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.Arrays;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.TreeMap;

/**
 * One column's surface for one heightmap kind, over every 16×16×16 section of
 * the column, loaded or not: what vanilla's {@code Heightmap} holds in a
 * {@code BitStorage}, without a bound on the column's height.
 *
 * <p>Two parts (Goal 3, "Surface tracker"):
 * <ul>
 *   <li><b>Tops.</b> For each of the 256 x/z of the column, vanilla's
 *       "first available" Y: one above the highest block that matches the
 *       kind, or the extent's lowest block Y if none does. Packed around a
 *       base: each top is {@code base + offset}, the offsets in as few bits as
 *       their spread needs, never spanning two {@code long}s. A query is O(1).
 *   <li><b>Masks.</b> A run-length list over section (cube) Y of 256-bit
 *       masks: bit {@code x + 16*z} of a cube's mask says whether any of the
 *       16 blocks at that x/z in that cube matches. Consecutive cubes with the
 *       same mask are one run, cubes with no match are no run at all, so the
 *       list grows with the column's vertical variety, not with its height.
 *       Setting a bit is O(log runs).
 * </ul>
 *
 * <p>The masks exist so that removing a column's top block does not scan the
 * column block by block, as vanilla does: the new top is found by scanning
 * the top's own cube below it, then walking the masks downwards to the next
 * cube with a match at that x/z, and reading that one cube, which may be
 * unloaded ({@link #firstAvailableBelow}). Masks are only as good as the
 * writes reported to them, so a tracker knows whether it has them: one made
 * from vanilla's packed tops (the client, an old save) has none and falls back
 * to vanilla's downward scan, cube by cube, over the cubes the caller says may
 * hold blocks. Either way the tops are exactly the ones vanilla's
 * {@code Heightmap} would hold, rule for rule ({@link #update}).
 *
 * <p><b>Contributions</b> (Q4, everything in 16×16×16 sections): what one
 * cube gives the index of its X/Z for one kind, a {@link Contribution}: its 256
 * local tops (the highest matching local Y per x/z, or none), the mask being
 * the x/z that have one. A cube keeps its contribution in its own payload, so
 * the index can be built from contributions ({@link #build}) and a cube put
 * into it ({@link #putContribution}) without reading any block: the walk down
 * the masks only asks other cubes for their local top, which their
 * contributions hold.
 *
 * <p>Stored forms (SAVE, storage format 7): the X/Z's index, every kind in one
 * ({@link #encodeIndex}, version {@value #INDEX_VERSION}), in the 2D data's
 * surface part; a cube's contributions, every kind in one
 * ({@link #encodeContributions}), in the cube payload's surface part.
 *
 * <p>Plain Java, no Minecraft. Not thread-safe, like vanilla's heightmap: one
 * thread at a time per column.
 */
public final class SurfaceTracker {

	/** The x/z positions of a column. */
	public static final int COLUMNS = 256;

	/** {@code long}s in one cube's 256-bit mask. */
	public static final int MASK_LONGS = 4;

	/** Returned by the navigation methods when there is no such cube; outside every extent. */
	public static final long NONE = Long.MIN_VALUE;

	/**
	 * Version byte of {@link #encodeIndex}, the stored form of an X/Z's whole
	 * index (every kind). SAVE: storage format 7.
	 */
	public static final int INDEX_VERSION = 2;

	/** Version byte of {@link #encodeContributions}. SAVE: storage format 7. */
	public static final int CONTRIBUTION_VERSION = 1;

	/** Most kinds one stored form holds: the count is an unsigned byte. */
	public static final int MAX_KINDS = 255;

	private static final int FLAG_MASKS_KNOWN = 1;

	/**
	 * Reads the cubes of the column the tracker belongs to, for one heightmap
	 * kind. Implemented by the caller; the tracker never holds one.
	 */
	public interface Cubes {
		/** {@link #highestMatch}'s answer for a cube that is there but cannot be read now: nothing is known about it. */
		int UNREADABLE = -2;

		/**
		 * The highest local Y in {@code 0..maxLocalY} at {@code x}/{@code z} of
		 * cube {@code cubeY} whose block matches the kind, −1 if none does (an
		 * absent cube holds none), or {@link #UNREADABLE}. May bring the cube into memory.
		 */
		int highestMatch(long cubeY, int x, int z, int maxLocalY);

		/**
		 * The highest cube strictly below {@code cubeY} that may hold a matching
		 * block, or {@link #NONE}. Used only by a tracker without masks. The
		 * default visits every cube.
		 */
		default long nextCubeBelow(long cubeY) {
			return cubeY - 1;
		}
	}

	/** Reads one cube in memory, for one heightmap kind. Implemented by the caller. */
	@FunctionalInterface
	public interface CubeBlocks {
		/** The highest local Y in {@code 0..maxLocalY} at {@code x}/{@code z} whose block matches the kind, −1 if none does. */
		int highestMatch(int x, int z, int maxLocalY);
	}

	/**
	 * One cube's contribution to its X/Z's index for one heightmap kind: per
	 * x/z of the cube, the highest local Y whose block matches the kind, or
	 * {@link #NO_MATCH}. Its {@link #mask} is the cube's mask in the index. Kept
	 * by the cube and updated with its blocks ({@link #update}). Not
	 * thread-safe: one thread at a time per cube, like the cube's blocks.
	 */
	public static final class Contribution {

		/** The local top of an x/z where no block of the cube matches. */
		public static final int NO_MATCH = -1;

		/** By {@link SurfaceTracker#index}; {@link #NO_MATCH} to 15. */
		private final byte[] localTops;

		/** A contribution of a cube with no matching block. */
		public Contribution() {
			this.localTops = new byte[COLUMNS];
			Arrays.fill(localTops, (byte) NO_MATCH);
		}

		private Contribution(byte[] localTops) {
			this.localTops = localTops;
		}

		/** The contribution read from a cube's blocks (the cube's part of vanilla's priming). */
		public static Contribution of(CubeBlocks blocks) {
			Contribution contribution = new Contribution();
			for (int i = 0; i < COLUMNS; i++) {
				int found = blocks.highestMatch(i & 15, i >>> 4, 15);
				if (found < NO_MATCH || found > 15) {
					throw new IllegalStateException("highest match " + found + " is not a local Y");
				}
				contribution.localTops[i] = (byte) found;
			}
			return contribution;
		}

		/** The highest matching local Y at {@code x}/{@code z}, or {@link #NO_MATCH}. */
		public int localTop(int x, int z) {
			return localTops[index(x, z)];
		}

		/** Sets the local top at {@code x}/{@code z}: {@link #NO_MATCH} to 15. */
		public void setLocalTop(int x, int z, int localTop) {
			if (localTop < NO_MATCH || localTop > 15) {
				throw new IllegalArgumentException("local top " + localTop + " is not a local Y");
			}
			localTops[index(x, z)] = (byte) localTop;
		}

		/**
		 * Vanilla's heightmap rule at the scale of one cube, for the block at
		 * local {@code x}, {@code localY}, {@code z} that has just been set: a
		 * matching block above the local top raises it; the local top's own
		 * block that stops matching lowers it to the next match below in the
		 * cube, read through {@code blocks} (the cube is in memory, it was just
		 * written). Call it for every block change of the cube.
		 *
		 * @return whether the local top changed
		 */
		public boolean update(int x, int localY, int z, boolean matches, CubeBlocks blocks) {
			if ((localY & ~15) != 0) {
				throw new IllegalArgumentException("local Y " + localY + " is outside a cube");
			}
			int i = index(x, z);
			int top = localTops[i];
			if (matches) {
				if (localY > top) {
					localTops[i] = (byte) localY;
					return true;
				}
				return false;
			}
			if (localY != top) {
				return false;
			}
			int found = localY == 0 ? NO_MATCH : blocks.highestMatch(x, z, localY - 1);
			if (found < NO_MATCH || found >= localY) {
				throw new IllegalStateException("highest match " + found + " below local Y " + localY);
			}
			localTops[i] = (byte) found;
			return true;
		}

		/** Whether no block of the cube matches. */
		public boolean isEmpty() {
			for (byte top : localTops) {
				if (top != NO_MATCH) {
					return false;
				}
			}
			return true;
		}

		/** The cube's 256-bit mask: bit {@code x + 16*z} set if any of its blocks there matches. A new array. */
		public long[] mask() {
			long[] mask = new long[MASK_LONGS];
			for (int i = 0; i < COLUMNS; i++) {
				if (localTops[i] != NO_MATCH) {
					mask[i >>> 6] |= 1L << (i & 63);
				}
			}
			return mask;
		}

		/** A copy that changes independently. */
		public Contribution copy() {
			return new Contribution(localTops.clone());
		}

		/** The body as stored: the four mask longs, then the local tops of the mask's x/z in index order, two per byte, high nibble first. */
		private void write(DataOutputStream out) throws IOException {
			for (long word : mask()) {
				out.writeLong(word);
			}
			int pending = -1;
			for (byte top : localTops) {
				if (top == NO_MATCH) {
					continue;
				}
				if (pending < 0) {
					pending = top;
				} else {
					out.writeByte((pending << 4) | top);
					pending = -1;
				}
			}
			if (pending >= 0) {
				out.writeByte(pending << 4);
			}
		}

		/** Reads {@link #write}'s body strictly: an empty mask or a set unused nibble is an {@code IOException}. */
		private static Contribution read(DataInputStream in) throws IOException {
			long[] mask = new long[MASK_LONGS];
			for (int w = 0; w < MASK_LONGS; w++) {
				mask[w] = in.readLong();
			}
			if (isZero(mask)) {
				throw new IOException("empty surface contribution");
			}
			Contribution contribution = new Contribution();
			int nibble = 0;
			int current = 0;
			for (int i = 0; i < COLUMNS; i++) {
				if (!bit(mask, i)) {
					continue;
				}
				if ((nibble & 1) == 0) {
					current = in.readUnsignedByte();
					contribution.localTops[i] = (byte) (current >>> 4);
				} else {
					contribution.localTops[i] = (byte) (current & 15);
				}
				nibble++;
			}
			if ((nibble & 1) != 0 && (current & 15) != 0) {
				throw new IOException("unused bits set in a surface contribution");
			}
			return contribution;
		}

		@Override
		public boolean equals(Object other) {
			return other instanceof Contribution that && Arrays.equals(localTops, that.localTops);
		}

		@Override
		public int hashCode() {
			return Arrays.hashCode(localTops);
		}

		@Override
		public String toString() {
			int count = 0;
			for (byte top : localTops) {
				if (top != NO_MATCH) {
					count++;
				}
			}
			return "Contribution[" + count + " x/z with a match]";
		}
	}

	/** A run of consecutive cubes sharing one mask; the mask array is never changed once made. */
	private record Run(long end, long[] mask) {
	}

	private final VerticalExtent extent;
	private long base;
	/** Bits per offset, 0 to 62; 0 means every top equals {@code base}. */
	private int bits;
	private long[] packed;
	/** By first cube Y; non-overlapping, masks never zero, no two adjacent runs with equal masks. */
	private final NavigableMap<Long, Run> runs = new TreeMap<>();
	private boolean masksKnown;

	/**
	 * A tracker whose every top is the extent's lowest block Y (vanilla's new
	 * heightmap) and which has no masks.
	 */
	public SurfaceTracker(VerticalExtent extent) {
		this.extent = Objects.requireNonNull(extent, "extent");
		this.base = extent.minBlockY();
		this.bits = 0;
		this.packed = new long[0];
	}

	/** A tracker of a column with no matching block at all: lowest tops, masks known (and empty). */
	public static SurfaceTracker ofEmptyColumn(VerticalExtent extent) {
		SurfaceTracker tracker = new SurfaceTracker(extent);
		tracker.masksKnown = true;
		return tracker;
	}

	/** The extent this tracker covers. */
	public VerticalExtent extent() {
		return extent;
	}

	/** Whether the masks reflect every block of the column (see the class comment). */
	public boolean masksKnown() {
		return masksKnown;
	}

	/** Bit and top index of {@code x}/{@code z}: vanilla's {@code x + z * 16}. */
	public static int index(int x, int z) {
		if ((x & ~15) != 0 || (z & ~15) != 0) {
			throw new IllegalArgumentException("x/z " + x + "/" + z + " is outside a column");
		}
		return x + z * 16;
	}

	// ---- tops ----

	/** Vanilla's {@code getFirstAvailable}: one above the highest matching block, or the extent's lowest block Y. */
	public long firstAvailable(int x, int z) {
		return top(index(x, z));
	}

	private long top(int i) {
		if (bits == 0) {
			return base;
		}
		int perLong = 64 / bits;
		return base + ((packed[i / perLong] >>> ((i % perLong) * bits)) & ((1L << bits) - 1));
	}

	/**
	 * Vanilla's {@code setHeight}.
	 *
	 * @throws IllegalArgumentException unless {@code firstAvailable} lies from
	 *         the extent's lowest block Y to one above its highest
	 */
	public void setFirstAvailable(int x, int z, long firstAvailable) {
		setTop(index(x, z), firstAvailable);
	}

	private void setTop(int i, long value) {
		if (value < extent.minBlockY() || value > extent.maxBlockY() + 1) {
			throw new IllegalArgumentException("first available Y " + value + " is outside " + extent);
		}
		long offset = value - base;
		if (offset >= 0 && (bits == 0 ? offset == 0 : offset < (1L << bits))) {
			if (bits != 0) {
				int perLong = 64 / bits;
				int shift = (i % perLong) * bits;
				long mask = ((1L << bits) - 1) << shift;
				packed[i / perLong] = (packed[i / perLong] & ~mask) | (offset << shift);
			}
			return;
		}
		long[] tops = tops();
		tops[i] = value;
		pack(tops);
	}

	/** All 256 tops, by {@link #index}. */
	public long[] tops() {
		long[] tops = new long[COLUMNS];
		for (int i = 0; i < COLUMNS; i++) {
			tops[i] = top(i);
		}
		return tops;
	}

	/** Packs {@code tops} around their lowest value, in as few bits as their spread needs. */
	private void pack(long[] tops) {
		long min = Long.MAX_VALUE;
		long max = Long.MIN_VALUE;
		for (long top : tops) {
			min = Math.min(min, top);
			max = Math.max(max, top);
		}
		int newBits = bitsFor(max - min);
		long[] newPacked = new long[packedLength(newBits)];
		if (newBits != 0) {
			int perLong = 64 / newBits;
			for (int i = 0; i < COLUMNS; i++) {
				newPacked[i / perLong] |= (tops[i] - min) << ((i % perLong) * newBits);
			}
		}
		this.base = min;
		this.bits = newBits;
		this.packed = newPacked;
	}

	/** Bits for offsets from 0 to {@code span} (at most 2^37 + 1 within the key). */
	private static int bitsFor(long span) {
		return span == 0 ? 0 : 64 - Long.numberOfLeadingZeros(span);
	}

	private static int packedLength(int bits) {
		if (bits == 0) {
			return 0;
		}
		int perLong = 64 / bits;
		return (COLUMNS + perLong - 1) / perLong;
	}

	// ---- masks ----

	/** Whether cube {@code cubeY}'s mask has the bit of {@code x}/{@code z}; false without masks. */
	public boolean hasMatchInCube(long cubeY, int x, int z) {
		Run run = runAt(cubeY);
		return run != null && bit(run.mask, index(x, z));
	}

	/** A copy of cube {@code cubeY}'s mask; all zero if it has no match or there are no masks. */
	public long[] cubeMask(long cubeY) {
		Run run = runAt(cubeY);
		return run == null ? new long[MASK_LONGS] : run.mask.clone();
	}

	/** Number of runs: what the masks cost, growing with vertical variety. */
	public int runCount() {
		return runs.size();
	}

	private Run runAt(long cubeY) {
		Map.Entry<Long, Run> entry = runs.floorEntry(cubeY);
		return entry != null && entry.getValue().end >= cubeY ? entry.getValue() : null;
	}

	private static boolean bit(long[] mask, int index) {
		return (mask[index >>> 6] & (1L << (index & 63))) != 0;
	}

	private static boolean isZero(long[] mask) {
		for (long word : mask) {
			if (word != 0) {
				return false;
			}
		}
		return true;
	}

	/** Gives cube {@code cubeY} the mask {@code mask} (kept, not copied: never changed afterwards). O(log runs). */
	private void putMask(long cubeY, long[] mask) {
		Map.Entry<Long, Run> entry = runs.floorEntry(cubeY);
		if (entry != null && entry.getValue().end >= cubeY) {
			long start = entry.getKey();
			Run run = entry.getValue();
			if (Arrays.equals(run.mask, mask)) {
				return;
			}
			runs.remove(start);
			if (start < cubeY) {
				runs.put(start, new Run(cubeY - 1, run.mask));
			}
			if (run.end > cubeY) {
				runs.put(cubeY + 1, new Run(run.end, run.mask));
			}
		}
		if (isZero(mask)) {
			return;
		}
		long start = cubeY;
		long end = cubeY;
		Map.Entry<Long, Run> below = runs.lowerEntry(cubeY);
		if (below != null && below.getValue().end == cubeY - 1 && Arrays.equals(below.getValue().mask, mask)) {
			start = below.getKey();
			runs.remove(start);
		}
		Run above = runs.get(cubeY + 1);
		if (above != null && Arrays.equals(above.mask, mask)) {
			end = above.end;
			runs.remove(cubeY + 1);
		}
		runs.put(start, new Run(end, mask));
	}

	private void setBit(long cubeY, int index, boolean value) {
		Run run = runAt(cubeY);
		long[] mask = run == null ? new long[MASK_LONGS] : run.mask.clone();
		if (value) {
			mask[index >>> 6] |= 1L << (index & 63);
		} else {
			mask[index >>> 6] &= ~(1L << (index & 63));
		}
		putMask(cubeY, mask);
	}

	/**
	 * The highest cube strictly below {@code cubeY} whose mask has the bit of
	 * {@code index}, or {@link #NONE}: the walk down the masks.
	 */
	private long nextCubeWithBitBelow(long cubeY, int index) {
		for (Map.Entry<Long, Run> entry = runs.floorEntry(cubeY - 1); entry != null; entry = runs.lowerEntry(entry.getKey())) {
			if (bit(entry.getValue().mask, index)) {
				return Math.min(entry.getValue().end, cubeY - 1);
			}
		}
		return NONE;
	}

	// ---- writes, as vanilla's Heightmap sees them ----

	/**
	 * Records that the block at {@code x}, {@code y}, {@code z} now matches the
	 * kind or not; the masks only, nothing without masks. Call it after the
	 * block has changed, for every change, also those {@link #update} ignores.
	 * On a block that stops matching, {@code cubes} reads that block's cube,
	 * which is in memory because it was just written.
	 */
	public void recordBlock(int x, long y, int z, boolean matches, Cubes cubes) {
		if (!masksKnown) {
			return;
		}
		long cubeY = extent.requireSection(VerticalExtent.sectionOf(y));
		int index = index(x, z);
		Run run = runAt(cubeY);
		boolean set = run != null && bit(run.mask, index);
		if (matches) {
			if (!set) {
				setBit(cubeY, index, true);
			}
		} else if (set) {
			int found = cubes.highestMatch(cubeY, x, z, 15);
			if (found == Cubes.UNREADABLE) {
				forgetMasks();
			} else if (found < 0) {
				setBit(cubeY, index, false);
			}
		}
	}

	/**
	 * Vanilla's {@code Heightmap.update}, rule for rule, for the block at
	 * {@code x}, {@code y}, {@code z} that has just been set: records it in the
	 * masks, then moves the top as vanilla would. The only difference is how
	 * the new top is found when the top block stops matching
	 * ({@link #firstAvailableBelow}); the result is the same.
	 *
	 * @return whether the top changed (vanilla's return value)
	 */
	public boolean update(int x, long y, int z, boolean matches, Cubes cubes) {
		recordBlock(x, y, z, matches, cubes);
		long firstAvailable = firstAvailable(x, z);
		if (y <= firstAvailable - 2) {
			return false;
		}
		if (matches) {
			if (y >= firstAvailable) {
				setFirstAvailable(x, z, y + 1);
				return true;
			}
		} else if (firstAvailable - 1 == y) {
			setFirstAvailable(x, z, firstAvailableBelow(x, y, z, cubes));
			return true;
		}
		return false;
	}

	/**
	 * One above the highest matching block strictly below {@code y} at
	 * {@code x}/{@code z}, or the extent's lowest block Y if there is none:
	 * vanilla's downward scan. With masks: the rest of {@code y}'s cube, then
	 * the next cube down with a match, which is read (it may be unloaded). A
	 * mask bit that the cube does not confirm is cleared and the walk goes on,
	 * so a stale bit costs a read, never a wrong top; a cube that cannot be read
	 * drops the masks, and the walk goes on without them. Without masks: every
	 * cube {@link Cubes#nextCubeBelow} names, top down.
	 */
	public long firstAvailableBelow(int x, long y, int z, Cubes cubes) {
		long cubeY = extent.requireSection(VerticalExtent.sectionOf(y));
		int localY = (int) (y & 15);
		if (localY > 0) {
			int found = cubes.highestMatch(cubeY, x, z, localY - 1);
			if (found >= 0) {
				return VerticalExtent.bottomBlockOf(cubeY) + found + 1;
			}
		}
		return firstAvailableBelowCube(cubeY, x, z, cubes);
	}

	/**
	 * One above the highest matching block in the cubes strictly below
	 * {@code cubeY} at {@code x}/{@code z}, or the extent's lowest block Y:
	 * {@link #firstAvailableBelow}'s walk once its own cube is done. Asks
	 * {@code cubes} only with a {@code maxLocalY} of 15.
	 */
	private long firstAvailableBelowCube(long cubeY, int x, int z, Cubes cubes) {
		if (masksKnown) {
			int index = index(x, z);
			for (long cube = nextCubeWithBitBelow(cubeY, index); cube != NONE; cube = nextCubeWithBitBelow(cube, index)) {
				int found = cubes.highestMatch(cube, x, z, 15);
				if (found >= 0) {
					return VerticalExtent.bottomBlockOf(cube) + found + 1;
				}
				if (found == Cubes.UNREADABLE) {
					forgetMasks();
					return scanBelow(cube, x, z, cubes);
				}
				setBit(cube, index, false);
			}
			return extent.minBlockY();
		}
		return scanBelow(cubeY, x, z, cubes);
	}

	/** The walk without masks over the cubes strictly below {@code cubeY}. */
	private long scanBelow(long cubeY, int x, int z, Cubes cubes) {
		for (long cube = cubes.nextCubeBelow(cubeY); cube != NONE && cube >= extent.minSectionY(); cube = cubes.nextCubeBelow(cube)) {
			int found = cubes.highestMatch(cube, x, z, 15);
			if (found >= 0) {
				return VerticalExtent.bottomBlockOf(cube) + found + 1;
			}
		}
		return extent.minBlockY();
	}

	// ---- rebuilding (vanilla's primeHeightmaps) ----

	/**
	 * Starts a rebuild from the column's blocks: the masks become known and
	 * empty, and are then filled with {@link #putCubeMask} for every cube that
	 * holds a match. The tops are left alone: vanilla's priming sets a top only
	 * where it finds a matching block.
	 */
	public void beginRebuild() {
		runs.clear();
		masksKnown = true;
	}

	/**
	 * Cube {@code cubeY}'s mask, as read from its blocks during a rebuild or a
	 * load: bit {@code x + 16*z} set if any of its 16 blocks there matches.
	 *
	 * @throws IllegalStateException without masks ({@link #beginRebuild} first)
	 */
	public void putCubeMask(long cubeY, long[] mask) {
		if (!masksKnown) {
			throw new IllegalStateException("this tracker has no masks to put a cube's mask into");
		}
		if (mask.length != MASK_LONGS) {
			throw new IllegalArgumentException("a cube mask is " + MASK_LONGS + " longs, not " + mask.length);
		}
		putMask(extent.requireSection(cubeY), mask.clone());
	}

	// ---- contributions (Q4: the index built from cubes) ----

	/**
	 * Puts cube {@code cubeY}'s contribution into the index in place of what
	 * the index held for that cube: its mask (with masks), every top it
	 * raises, and every top that lay in this cube and now lies lower. No block
	 * is read: a top that leaves the cube downwards is found by walking the
	 * masks below it, which asks {@code cubes} only about cubes strictly below
	 * {@code cubeY} and only with a {@code maxLocalY} of 15, a question a
	 * cube's contribution answers ({@link Contribution#localTop}). For a cube
	 * that is generated, imported or replaced as a whole; block by block,
	 * {@link #update} keeps the index.
	 *
	 * @return whether a top changed
	 */
	public boolean putContribution(long cubeY, Contribution contribution, Cubes cubes) {
		extent.requireSection(cubeY);
		if (masksKnown) {
			putMask(cubeY, contribution.mask());
		}
		long bottom = VerticalExtent.bottomBlockOf(cubeY);
		long[] tops = tops();
		boolean changed = false;
		for (int i = 0; i < COLUMNS; i++) {
			int local = contribution.localTops[i];
			long own = local == Contribution.NO_MATCH ? NONE : bottom + local + 1;
			long top = tops[i];
			boolean topInCube = top > bottom && top <= bottom + 16;
			long next;
			if (own > top) {
				next = own;
			} else if (topInCube && own != top) {
				next = own != NONE ? own : firstAvailableBelowCube(cubeY, i & 15, i >>> 4, cubes);
			} else {
				continue;
			}
			tops[i] = next;
			changed = true;
		}
		if (changed) {
			pack(tops);
		}
		return changed;
	}

	/**
	 * The index of an X/Z for one kind, built from the contributions of its
	 * cubes by cube Y (cubes not named contribute nothing), with masks: the
	 * same tops and masks as a tracker that saw every block. Reads no block.
	 *
	 * @throws IllegalArgumentException if a cube lies outside {@code extent}
	 */
	public static SurfaceTracker build(VerticalExtent extent, Map<Long, Contribution> contributions) {
		SurfaceTracker tracker = ofEmptyColumn(extent);
		long[] tops = new long[COLUMNS];
		Arrays.fill(tops, extent.minBlockY());
		for (Map.Entry<Long, Contribution> entry : contributions.entrySet()) {
			long cubeY = extent.requireSection(entry.getKey());
			Contribution contribution = entry.getValue();
			tracker.putMask(cubeY, contribution.mask());
			long bottom = VerticalExtent.bottomBlockOf(cubeY);
			for (int i = 0; i < COLUMNS; i++) {
				int local = contribution.localTops[i];
				if (local != Contribution.NO_MATCH) {
					tops[i] = Math.max(tops[i], bottom + local + 1);
				}
			}
		}
		tracker.pack(tops);
		return tracker;
	}

	/**
	 * Everything-cubic step 25 (vanilla import): the index of an X/Z for every kind of {@code kinds}, each
	 * built by {@link #build} from the contributions of its cubes ({@code byCube}: by cube Y, each by kind;
	 * a kind a cube does not name contributes nothing). A kind no cube matches is in the index all the
	 * same, with no top, as a tracker that saw every block and no match has it. Reads no block.
	 *
	 * @throws IllegalArgumentException if a cube lies outside {@code extent}
	 */
	public static TreeMap<String, SurfaceTracker> buildIndex(VerticalExtent extent, java.util.Collection<String> kinds,
			Map<Long, Map<String, Contribution>> byCube) {
		TreeMap<String, SurfaceTracker> index = new TreeMap<>();
		for (String kind : kinds) {
			Map<Long, Contribution> ofKind = new TreeMap<>();
			byCube.forEach((cubeY, byKind) -> {
				Contribution contribution = byKind.get(kind);
				if (contribution != null) {
					ofKind.put(cubeY, contribution);
				}
			});
			index.put(kind, build(extent, ofKind));
		}
		return index;
	}

	/** Drops the masks: from now on the tracker scans as vanilla does. */
	public void forgetMasks() {
		runs.clear();
		masksKnown = false;
	}

	// ---- vanilla's packed form (the client's, and vanilla's chunk tag) ----

	/** Vanilla's bits per top for a chunk {@code height} blocks tall: {@code Mth.ceillog2(height + 1)}. */
	public static int vanillaBits(long height) {
		if (height < 1 || height > Integer.MAX_VALUE - 1) {
			throw new IllegalArgumentException("height " + height + " is not a vanilla chunk's");
		}
		return 32 - Integer.numberOfLeadingZeros((int) height);
	}

	/**
	 * The tops as vanilla's {@code SimpleBitStorage} holds them for a chunk from
	 * block Y {@code minY}, {@code height} blocks tall: each top minus
	 * {@code minY}, in {@link #vanillaBits} bits, never spanning two longs.
	 *
	 * @throws IllegalStateException if a top lies outside that chunk
	 */
	public long[] toVanillaRaw(long minY, long height) {
		int vanillaBits = vanillaBits(height);
		int perLong = 64 / vanillaBits;
		long[] raw = new long[(COLUMNS + perLong - 1) / perLong];
		for (int i = 0; i < COLUMNS; i++) {
			long value = top(i) - minY;
			if (value < 0 || value > height) {
				throw new IllegalStateException("top " + top(i) + " lies outside the chunk from Y " + minY + ", " + height + " tall");
			}
			raw[i / perLong] |= value << ((i % perLong) * vanillaBits);
		}
		return raw;
	}

	/**
	 * Sets the tops from vanilla's packed form (see {@link #toVanillaRaw}) and
	 * drops the masks, which vanilla's form does not have.
	 *
	 * @throws IllegalArgumentException if {@code raw} has the wrong length or a
	 *         top outside the extent
	 */
	public void setFromVanillaRaw(long[] raw, long minY, long height) {
		int vanillaBits = vanillaBits(height);
		int perLong = 64 / vanillaBits;
		if (raw.length != (COLUMNS + perLong - 1) / perLong) {
			throw new IllegalArgumentException("vanilla heightmap data of " + raw.length + " longs for a chunk " + height + " tall");
		}
		long mask = (1L << vanillaBits) - 1;
		long[] tops = new long[COLUMNS];
		for (int i = 0; i < COLUMNS; i++) {
			tops[i] = minY + ((raw[i / perLong] >>> ((i % perLong) * vanillaBits)) & mask);
			if (tops[i] < extent.minBlockY() || tops[i] > extent.maxBlockY() + 1) {
				throw new IllegalArgumentException("vanilla heightmap top " + tops[i] + " is outside " + extent);
			}
		}
		pack(tops);
		forgetMasks();
	}

	// ---- the wide packed form (the chunk packet's where the extent is taller than a vanilla chunk can be) ----

	/**
	 * The tops for a level whose height does not fit vanilla's packed form (Goal 5: the key's range, 2^37 blocks): the
	 * lowest top, the bits per top, then each top minus the lowest in that many bits, never spanning two longs. As
	 * small as vanilla's form while the tops lie within a vanilla height of each other.
	 */
	public long[] toWideRaw() {
		long lowest = Long.MAX_VALUE;
		long highest = Long.MIN_VALUE;
		for (int i = 0; i < COLUMNS; i++) {
			lowest = Math.min(lowest, top(i));
			highest = Math.max(highest, top(i));
		}
		int wideBits = Math.max(1, 64 - Long.numberOfLeadingZeros(highest - lowest));
		int perLong = 64 / wideBits;
		long[] raw = new long[2 + (COLUMNS + perLong - 1) / perLong];
		raw[0] = lowest;
		raw[1] = wideBits;
		for (int i = 0; i < COLUMNS; i++) {
			raw[2 + i / perLong] |= (top(i) - lowest) << ((i % perLong) * wideBits);
		}
		return raw;
	}

	/**
	 * Sets the tops from the wide packed form (see {@link #toWideRaw}) and drops the masks, which it does not have.
	 *
	 * @throws IllegalArgumentException if {@code raw} is not such a form or has a top outside the extent
	 */
	public void setFromWideRaw(long[] raw) {
		if (raw.length < 3 || raw[1] < 1 || raw[1] > 63) {
			throw new IllegalArgumentException("wide heightmap data of " + raw.length + " longs");
		}
		int wideBits = (int) raw[1];
		int perLong = 64 / wideBits;
		if (raw.length != 2 + (COLUMNS + perLong - 1) / perLong) {
			throw new IllegalArgumentException("wide heightmap data of " + raw.length + " longs for " + wideBits + " bits");
		}
		long mask = (1L << wideBits) - 1;
		long[] tops = new long[COLUMNS];
		for (int i = 0; i < COLUMNS; i++) {
			tops[i] = raw[0] + ((raw[2 + i / perLong] >>> ((i % perLong) * wideBits)) & mask);
			if (tops[i] < extent.minBlockY() || tops[i] > extent.maxBlockY() + 1) {
				throw new IllegalArgumentException("wide heightmap top " + tops[i] + " is outside " + extent);
			}
		}
		pack(tops);
		forgetMasks();
	}

	/** Whether a level {@code height} blocks tall has vanilla's packed form (see {@link #vanillaBits}); else the wide one. */
	public static boolean hasVanillaForm(long height) {
		return height >= 1 && height <= Integer.MAX_VALUE - 1;
	}

	// ---- the stored forms ----

	/**
	 * One kind's body as stored in the index ({@link #encodeIndex}): byte flags
	 * (bit 0: masks known), long base, byte bits, the packed offsets, then
	 * (with masks) int run count and per run long first cube Y, long last cube
	 * Y, four mask longs. Big-endian. The tops are re-packed around their
	 * lowest value first.
	 */
	private void writeBody(DataOutputStream out) throws IOException {
		pack(tops());
		out.writeByte(masksKnown ? FLAG_MASKS_KNOWN : 0);
		out.writeLong(base);
		out.writeByte(bits);
		for (long word : packed) {
			out.writeLong(word);
		}
		if (masksKnown) {
			out.writeInt(runs.size());
			for (Map.Entry<Long, Run> entry : runs.entrySet()) {
				out.writeLong(entry.getKey());
				out.writeLong(entry.getValue().end);
				for (long word : entry.getValue().mask) {
					out.writeLong(word);
				}
			}
		}
	}

	/**
	 * Reads {@link #writeBody}'s body strictly: anything it would not have
	 * written (unknown flags, tops outside {@code extent}, unused bits set,
	 * runs out of order, overlapping, empty or not merged) is an
	 * {@code IOException}.
	 */
	private static SurfaceTracker readBody(DataInputStream in, VerticalExtent extent) throws IOException {
		SurfaceTracker tracker = new SurfaceTracker(extent);
		int flags = in.readUnsignedByte();
		if ((flags & ~FLAG_MASKS_KNOWN) != 0) {
			throw new IOException("unknown surface tracker flags " + flags);
		}
		long base = in.readLong();
		int bits = in.readUnsignedByte();
		if (bits > 62) {
			throw new IOException("surface tracker tops in " + bits + " bits");
		}
		long[] packed = new long[packedLength(bits)];
		for (int i = 0; i < packed.length; i++) {
			packed[i] = in.readLong();
		}
		if (bits != 0) {
			int perLong = 64 / bits;
			int lastCount = COLUMNS - (packed.length - 1) * perLong;
			for (int i = 0; i < packed.length; i++) {
				int used = (i == packed.length - 1 ? lastCount : perLong) * bits;
				if (used < 64 && (packed[i] >>> used) != 0) {
					throw new IOException("unused bits set in the surface tracker's tops");
				}
			}
		}
		tracker.base = base;
		tracker.bits = bits;
		tracker.packed = packed;
		long min = Long.MAX_VALUE;
		for (long top : tracker.tops()) {
			if (top < extent.minBlockY() || top > extent.maxBlockY() + 1) {
				throw new IOException("surface tracker top " + top + " is outside " + extent);
			}
			min = Math.min(min, top);
		}
		if (min != base) {
			throw new IOException("surface tracker tops are not packed around their lowest value");
		}
		if ((flags & FLAG_MASKS_KNOWN) != 0) {
			tracker.masksKnown = true;
			int count = in.readInt();
			if (count < 0) {
				throw new IOException("negative surface tracker run count " + count);
			}
			long previousEnd = Long.MIN_VALUE;
			long[] previousMask = null;
			for (int r = 0; r < count; r++) {
				long start = in.readLong();
				long end = in.readLong();
				long[] mask = new long[MASK_LONGS];
				for (int w = 0; w < MASK_LONGS; w++) {
					mask[w] = in.readLong();
				}
				if (start > end || !extent.containsSection(start) || !extent.containsSection(end)) {
					throw new IOException("surface tracker run " + start + " to " + end + " is outside " + extent);
				}
				if (previousMask != null && start <= previousEnd) {
					throw new IOException("surface tracker runs out of order or overlapping at cube Y " + start);
				}
				if (isZero(mask)) {
					throw new IOException("empty surface tracker run at cube Y " + start);
				}
				if (previousMask != null && start == previousEnd + 1 && Arrays.equals(previousMask, mask)) {
					throw new IOException("surface tracker runs not merged at cube Y " + start);
				}
				tracker.runs.put(start, new Run(end, mask));
				previousEnd = end;
				previousMask = mask;
			}
		}
		return tracker;
	}

	/**
	 * An X/Z's whole index as stored in its 2D data (storage format 7): byte
	 * version {@value #INDEX_VERSION}, unsigned byte kind count, then per kind
	 * in ascending order of name its name ({@code writeUTF}) and its body as in
	 * {@link #writeBody}. Big-endian. The kinds'
	 * names are the caller's (vanilla's heightmap names); every tracker must
	 * cover the same extent.
	 *
	 * @throws IllegalArgumentException with more than {@value #MAX_KINDS}
	 *         kinds, an empty name or trackers over different extents
	 */
	public static byte[] encodeIndex(Map<String, SurfaceTracker> byKind) {
		TreeMap<String, SurfaceTracker> sorted = new TreeMap<>(byKind);
		checkKindCount(sorted.size());
		VerticalExtent extent = null;
		for (SurfaceTracker tracker : sorted.values()) {
			if (extent != null && !extent.equals(tracker.extent)) {
				throw new IllegalArgumentException("one index over " + extent + " and " + tracker.extent);
			}
			extent = tracker.extent;
		}
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (DataOutputStream out = new DataOutputStream(bytes)) {
			out.writeByte(INDEX_VERSION);
			out.writeByte(sorted.size());
			for (Map.Entry<String, SurfaceTracker> entry : sorted.entrySet()) {
				writeKind(out, entry.getKey());
				entry.getValue().writeBody(out);
			}
		} catch (IOException e) {
			throw new IllegalStateException("in-memory write failed", e);
		}
		return bytes.toByteArray();
	}

	/**
	 * Reads what {@link #encodeIndex} wrote, strictly: another version, names
	 * empty or not in ascending order, a kind's body that {@link #readBody}
	 * refuses, truncation or trailing bytes is an {@code IOException}.
	 */
	public static TreeMap<String, SurfaceTracker> decodeIndex(byte[] bytes, VerticalExtent extent) throws IOException {
		try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
			int version = in.readUnsignedByte();
			if (version != INDEX_VERSION) {
				throw new IOException("surface index version " + version + ", expected " + INDEX_VERSION);
			}
			int count = in.readUnsignedByte();
			TreeMap<String, SurfaceTracker> byKind = new TreeMap<>();
			for (int k = 0; k < count; k++) {
				String kind = readKind(in, byKind);
				byKind.put(kind, readBody(in, extent));
			}
			if (in.read() != -1) {
				throw new IOException("trailing bytes after the surface index");
			}
			return byKind;
		} catch (EOFException e) {
			throw new IOException("truncated surface index", e);
		}
	}

	/**
	 * A cube's contributions as stored in its payload (storage format 7), or
	 * {@code null} if no kind has a match there (the payload's surface part is
	 * then absent): byte version {@value #CONTRIBUTION_VERSION}, unsigned byte
	 * count of the kinds with a match, then per kind in ascending order of
	 * name its name ({@code writeUTF}), its four mask longs and the local tops
	 * of the mask's x/z in index order, two per byte, high nibble first (an odd
	 * last one with a zero low nibble). Big-endian.
	 *
	 * @throws IllegalArgumentException with more than {@value #MAX_KINDS} kinds or an empty name
	 */
	public static byte[] encodeContributions(Map<String, Contribution> byKind) {
		TreeMap<String, Contribution> sorted = new TreeMap<>();
		for (Map.Entry<String, Contribution> entry : byKind.entrySet()) {
			if (!entry.getValue().isEmpty()) {
				sorted.put(entry.getKey(), entry.getValue());
			}
		}
		if (sorted.isEmpty()) {
			return null;
		}
		checkKindCount(sorted.size());
		ByteArrayOutputStream bytes = new ByteArrayOutputStream(2 + sorted.size() * 180);
		try (DataOutputStream out = new DataOutputStream(bytes)) {
			out.writeByte(CONTRIBUTION_VERSION);
			out.writeByte(sorted.size());
			for (Map.Entry<String, Contribution> entry : sorted.entrySet()) {
				writeKind(out, entry.getKey());
				entry.getValue().write(out);
			}
		} catch (IOException e) {
			throw new IllegalStateException("in-memory write failed", e);
		}
		return bytes.toByteArray();
	}

	/**
	 * Reads what {@link #encodeContributions} wrote, strictly: another
	 * version, no kind, names empty or not in ascending order, an empty mask,
	 * a set unused nibble, truncation or trailing bytes is an
	 * {@code IOException}. Kinds not named contribute nothing.
	 */
	public static TreeMap<String, Contribution> decodeContributions(byte[] bytes) throws IOException {
		try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
			int version = in.readUnsignedByte();
			if (version != CONTRIBUTION_VERSION) {
				throw new IOException("surface contribution version " + version + ", expected " + CONTRIBUTION_VERSION);
			}
			int count = in.readUnsignedByte();
			if (count == 0) {
				throw new IOException("surface contributions of no kind");
			}
			TreeMap<String, Contribution> byKind = new TreeMap<>();
			for (int k = 0; k < count; k++) {
				String kind = readKind(in, byKind);
				byKind.put(kind, Contribution.read(in));
			}
			if (in.read() != -1) {
				throw new IOException("trailing bytes after the surface contributions");
			}
			return byKind;
		} catch (EOFException e) {
			throw new IOException("truncated surface contributions", e);
		}
	}

	private static void checkKindCount(int count) {
		if (count > MAX_KINDS) {
			throw new IllegalArgumentException(count + " heightmap kinds, at most " + MAX_KINDS);
		}
	}

	private static void writeKind(DataOutputStream out, String kind) throws IOException {
		if (kind.isEmpty()) {
			throw new IllegalArgumentException("a heightmap kind without a name");
		}
		out.writeUTF(kind);
	}

	/** A kind's name, which must be non-empty and follow every name already read. */
	private static String readKind(DataInputStream in, TreeMap<String, ?> read) throws IOException {
		String kind = in.readUTF();
		if (kind.isEmpty()) {
			throw new IOException("a heightmap kind without a name");
		}
		if (!read.isEmpty() && kind.compareTo(read.lastKey()) <= 0) {
			throw new IOException("heightmap kind " + kind + " out of order or repeated");
		}
		return kind;
	}

	/** A deep copy: same tops, same masks (mask arrays are never changed, so they are shared). */
	public SurfaceTracker copy() {
		SurfaceTracker copy = new SurfaceTracker(extent);
		copy.base = base;
		copy.bits = bits;
		copy.packed = packed.clone();
		copy.runs.putAll(runs);
		copy.masksKnown = masksKnown;
		return copy;
	}

	/** Same extent, same tops, same masks (or both without). */
	@Override
	public boolean equals(Object other) {
		if (!(other instanceof SurfaceTracker that)) {
			return false;
		}
		if (!extent.equals(that.extent) || masksKnown != that.masksKnown || !Arrays.equals(tops(), that.tops())
				|| runs.size() != that.runs.size()) {
			return false;
		}
		for (Map.Entry<Long, Run> entry : runs.entrySet()) {
			Run theirs = that.runs.get(entry.getKey());
			if (theirs == null || theirs.end != entry.getValue().end || !Arrays.equals(theirs.mask, entry.getValue().mask)) {
				return false;
			}
		}
		return true;
	}

	@Override
	public int hashCode() {
		return Objects.hash(extent, masksKnown, Arrays.hashCode(tops()), runs.size());
	}

	@Override
	public String toString() {
		return "SurfaceTracker[" + extent + ", tops from " + base + " in " + bits + " bits, "
				+ (masksKnown ? runs.size() + " runs" : "no masks") + "]";
	}
}
