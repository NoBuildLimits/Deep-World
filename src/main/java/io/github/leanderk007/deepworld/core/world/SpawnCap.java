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

import io.github.leanderk007.deepworld.core.chunk.CubeResidency.Cube;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.TreeSet;

/**
 * Natural spawning per cube (Goal 3, "Spawning"): the mob cap, as plain
 * arithmetic.
 *
 * <p>Vanilla caps each category at its maximum × the chunks within 8 of a
 * player ÷ 17² (289, the chunks one lone player has). Per cube the same rule
 * counts cubes: maximum × the cubes within 8 of a player ÷ 17³ (4 913). "Within
 * 8" is Chebyshev distance in cube coordinates, as vanilla's chunk counter
 * measures chunks, and only cubes inside the extent count.
 *
 * <p>Plain Java, no Minecraft; stateless.
 */
public final class SpawnCap {

	/** Vanilla's spawning radius around a player, in chunks; here in cubes. */
	public static final int RADIUS = 8;

	/** Cubes within {@link #RADIUS} of one player: 17³. */
	public static final int CUBES_OF_ONE_PLAYER = (2 * RADIUS + 1) * (2 * RADIUS + 1) * (2 * RADIUS + 1);

	private SpawnCap() {
	}

	/**
	 * A category's cap: {@code categoryMax × cubesNearPlayers ÷ 4 913}, rounded
	 * down as vanilla's integer arithmetic rounds.
	 */
	public static long cap(int categoryMax, long cubesNearPlayers) {
		if (categoryMax < 0 || cubesNearPlayers < 0) {
			throw new IllegalArgumentException("a negative maximum or cube count");
		}
		return Math.multiplyExact((long) categoryMax, cubesNearPlayers) / CUBES_OF_ONE_PLAYER;
	}

	/** Whether {@code cube} lies within {@link #RADIUS} of {@code player} (both in cube coordinates). */
	public static boolean near(Cube player, Cube cube) {
		return Math.abs(cube.x() - player.x()) <= RADIUS
				&& Math.abs(cube.y() - player.y()) <= RADIUS
				&& Math.abs(cube.z() - player.z()) <= RADIUS;
	}

	/**
	 * The number of distinct cubes inside {@code extent} within
	 * {@link #RADIUS} of any of {@code players}: the volume of a union of
	 * boxes, computed exactly by sweeping X, then Y, then merging Z intervals.
	 * O(n³ log n) for n players; never touches a cube one by one.
	 */
	public static long cubesNearPlayers(VerticalExtent extent, Collection<Cube> players) {
		List<long[]> boxes = new ArrayList<>(players.size()); // x0, x1, y0, y1, z0, z1, ends exclusive
		for (Cube player : players) {
			long y0 = Math.max(extent.minSectionY(), player.y() - RADIUS);
			long y1 = Math.min(extent.maxSectionY(), player.y() + RADIUS) + 1;
			if (y0 < y1) {
				boxes.add(new long[] {player.x() - RADIUS, player.x() + RADIUS + 1, y0, y1, player.z() - RADIUS, player.z() + RADIUS + 1});
			}
		}
		TreeSet<Long> xs = new TreeSet<>();
		for (long[] box : boxes) {
			xs.add(box[0]);
			xs.add(box[1]);
		}
		long total = 0;
		Long previousX = null;
		for (long x : xs) {
			if (previousX != null) {
				long px = previousX;
				List<long[]> slab = boxes.stream().filter(b -> b[0] <= px && b[1] >= x).toList();
				total += (x - px) * area(slab);
			}
			previousX = x;
		}
		return total;
	}

	/** Union area in Y and Z of the boxes' rectangles. */
	private static long area(List<long[]> boxes) {
		TreeSet<Long> ys = new TreeSet<>();
		for (long[] box : boxes) {
			ys.add(box[2]);
			ys.add(box[3]);
		}
		long area = 0;
		Long previousY = null;
		for (long y : ys) {
			if (previousY != null) {
				long py = previousY;
				List<long[]> intervals = new ArrayList<>(boxes.stream().filter(b -> b[2] <= py && b[3] >= y).toList());
				intervals.sort((a, b) -> Long.compare(a[4], b[4]));
				long length = 0;
				long start = Long.MIN_VALUE;
				long end = Long.MIN_VALUE;
				for (long[] interval : intervals) {
					if (interval[4] > end) {
						length += end - start;
						start = interval[4];
						end = interval[5];
					} else {
						end = Math.max(end, interval[5]);
					}
				}
				length += end - start;
				area += (y - py) * length;
			}
			previousY = y;
		}
		return area;
	}
}
