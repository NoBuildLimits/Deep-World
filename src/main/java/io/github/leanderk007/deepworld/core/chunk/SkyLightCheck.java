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

/**
 * Whether a section's stored sky light still fits what sees the sky. Sky light is 15 exactly where a block sees the sky
 * (at or above the lowest source of its X/Z) and less everywhere else. Stored light is trusted, but a block placed or
 * removed far above changes what sees the sky below it while the cubes there are only stored: their light is then out of
 * date all through, not only at their edges ({@link CubeEdges}).
 */
public final class SkyLightCheck {

	/** Receives a position inside a section, each 0 to 15. */
	@FunctionalInterface
	public interface LocalConsumer {
		void accept(int x, int y, int z);
	}

	private SkyLightCheck() {
	}

	/**
	 * Calls {@code consumer} with every position of the section whose lowest block is at {@code minY} that has 15 without
	 * seeing the sky, or sees the sky without having 15.
	 *
	 * @param uniform          the one level the whole layer holds, or -1 to read {@code data}
	 * @param data             2048 bytes, two 4-bit levels each, x first, then z, then y; not read if {@code uniform} is not -1
	 * @param lowestSourceYs   the lowest Y that sees the sky, by x + z * 16
	 */
	public static void forEachMismatch(int uniform, byte[] data, long[] lowestSourceYs, long minY, LocalConsumer consumer) {
		for (int column = 0; column < 256; column++) {
			int x = column & 15;
			int z = column >> 4;
			// The local Y from which the blocks see the sky: 0 for all of them, 16 for none. Compared, not subtracted: a
			// source can be Long.MIN_VALUE.
			long lowest = lowestSourceYs[column];
			int from = lowest <= minY ? 0 : lowest > minY + 15 ? 16 : (int) (lowest - minY);
			if (uniform >= 0 && (uniform == 15 ? from == 0 : from == 16)) {
				continue;
			}
			for (int y = 0; y < 16; y++) {
				int level = uniform;
				if (uniform < 0) {
					int index = y << 8 | column;
					level = data[index >> 1] >> ((index & 1) << 2) & 15;
				}
				if ((level == 15) != (y >= from)) {
					consumer.accept(x, y, z);
				}
			}
		}
	}
}
