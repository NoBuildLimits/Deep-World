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

/**
 * DeepWorld's wide position key: 39 bits X, 39 bits Z, 37 bits Y.
 *
 * <p>In memory this is simply three {@code long}s with range validation; the
 * packed 115-bit form exists only at the file boundary, because Java has no
 * 128-bit primitive. Vanilla's own 64-bit {@code BlockPos} packing is left
 * untouched.
 *
 * <p>The three coordinates are block positions; a section is addressed by the
 * block position of its lowest corner.
 *
 * <p>On-disk form, two {@code long}s, 13 empty bits written as zero and
 * verified on read:
 *
 * <pre>
 * high: [63..51] empty (13, zero)  [50..12] X (39)  [11..0] Y, upper 12 bits
 * low:  [63..25] Z (39)                            [24..0] Y, lower 25 bits
 * </pre>
 *
 * <p>Y is the field that has to be split: no two of 39, 39 and 37 bits fit
 * into one {@code long} together. Putting the empty bits in the most
 * significant position keeps the pair readable as a 128-bit number with
 * leading zeroes. Those 13 bits stay empty: the layout is final, and they are
 * not reserve for a wider field (see the Goal section of
 * {@code docs/decisions.md}).
 *
 * <p>Plain Java, no Minecraft or loader dependency.
 */
public record DeepPos(long x, long y, long z) {

	/** Bits per horizontal axis. */
	public static final int HORIZONTAL_BITS = 39;

	/** Bits for the vertical axis. */
	public static final int VERTICAL_BITS = 37;

	/** The 13 empty bits of the packed form: written as zero, verified on read, never used for a wider field. */
	public static final int EMPTY_BITS = 13;

	/** Lowest addressable X or Z, −2^38. */
	public static final long MIN_HORIZONTAL = -(1L << (HORIZONTAL_BITS - 1));

	/** Highest addressable X or Z, 2^38 − 1. */
	public static final long MAX_HORIZONTAL = (1L << (HORIZONTAL_BITS - 1)) - 1;

	/** Lowest addressable Y, −2^36. */
	public static final long MIN_VERTICAL = -(1L << (VERTICAL_BITS - 1));

	/** Highest addressable Y, 2^36 − 1. */
	public static final long MAX_VERTICAL = (1L << (VERTICAL_BITS - 1)) - 1;

	/** Bits of Y carried by the high word. */
	private static final int Y_UPPER_BITS = 12;

	/** Bits of Y carried by the low word. */
	private static final int Y_LOWER_BITS = VERTICAL_BITS - Y_UPPER_BITS;

	private static final long HORIZONTAL_MASK = (1L << HORIZONTAL_BITS) - 1;
	private static final long VERTICAL_MASK = (1L << VERTICAL_BITS) - 1;
	private static final long Y_UPPER_MASK = (1L << Y_UPPER_BITS) - 1;
	private static final long Y_LOWER_MASK = (1L << Y_LOWER_BITS) - 1;

	/** First bit of the empty field in the high word. */
	private static final int EMPTY_SHIFT = Long.SIZE - EMPTY_BITS;

	public DeepPos {
		checkHorizontal(x, "x");
		checkHorizontal(z, "z");
		if (y < MIN_VERTICAL || y > MAX_VERTICAL) {
			throw new IllegalArgumentException(
					"y out of range: " + y + " (allowed " + MIN_VERTICAL + " to " + MAX_VERTICAL + ")");
		}
	}

	private static void checkHorizontal(long value, String axis) {
		if (value < MIN_HORIZONTAL || value > MAX_HORIZONTAL) {
			throw new IllegalArgumentException(
					axis + " out of range: " + value + " (allowed " + MIN_HORIZONTAL + " to " + MAX_HORIZONTAL + ")");
		}
	}

	/** True if all three coordinates are inside the addressable range. */
	public static boolean isAddressable(long x, long y, long z) {
		return x >= MIN_HORIZONTAL && x <= MAX_HORIZONTAL
				&& z >= MIN_HORIZONTAL && z <= MAX_HORIZONTAL
				&& y >= MIN_VERTICAL && y <= MAX_VERTICAL;
	}

	/** High word of the packed form: the empty bits, X, and the upper bits of Y. */
	public long packedHigh() {
		return ((x & HORIZONTAL_MASK) << Y_UPPER_BITS) | ((y & VERTICAL_MASK) >>> Y_LOWER_BITS);
	}

	/** Low word of the packed form: Z and the lower bits of Y. */
	public long packedLow() {
		return ((z & HORIZONTAL_MASK) << Y_LOWER_BITS) | (y & Y_LOWER_MASK);
	}

	/**
	 * Reads a position back from its packed form.
	 *
	 * @throws IllegalArgumentException if any of the 13 empty bits is set
	 */
	public static DeepPos unpack(long high, long low) {
		long empty = high >>> EMPTY_SHIFT;
		if (empty != 0L) {
			throw new IllegalArgumentException(
					"the 13 empty bits must be zero, got 0x" + Long.toHexString(empty));
		}

		long packedY = ((high & Y_UPPER_MASK) << Y_LOWER_BITS) | (low & Y_LOWER_MASK);

		return new DeepPos(
				signExtend((high >>> Y_UPPER_BITS) & HORIZONTAL_MASK, HORIZONTAL_BITS),
				signExtend(packedY, VERTICAL_BITS),
				signExtend(low >>> Y_LOWER_BITS, HORIZONTAL_BITS));
	}

	/** Restores the sign of a two's-complement value held in the low {@code bits} bits. */
	private static long signExtend(long value, int bits) {
		int shift = Long.SIZE - bits;
		return (value << shift) >> shift;
	}

	@Override
	public String toString() {
		return "DeepPos[" + x + ", " + y + ", " + z + "]";
	}
}
