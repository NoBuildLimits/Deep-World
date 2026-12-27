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

import io.github.leanderk007.deepworld.core.chunk.CubeResidency.Cube;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * {@code /forceload}'s area ("Everything in 16×16×16 sections", decision 1 and Q10 of
 * 8 December 2026): the box of cubes from {@code min} to {@code max} (inclusive) that
 * contain a position of the box between two block positions. At most
 * {@link #MAX_CUBES} of them are forced at once. Plain Java, no Minecraft.
 */
public record ForceLoadArea(Cube min, Cube max) {

	/** Q10: as many cubes as vanilla's 256 chunks. */
	public static final int MAX_CUBES = 256;

	public ForceLoadArea {
		// The same box as an area ticket's: Ticket checks the corners.
		new CubeResidency.Ticket(Objects.requireNonNull(min, "min"), Objects.requireNonNull(max, "max"), 0, false);
	}

	/** The cubes containing a position of the box between blocks {@code a} and {@code b}, corners in either order. */
	public static ForceLoadArea between(long ax, long ay, long az, long bx, long by, long bz) {
		CubeResidency.Ticket box = CubeResidency.Ticket.area(Cube.containing(ax, ay, az), Cube.containing(bx, by, bz), 0);
		return new ForceLoadArea(box.min(), box.max());
	}

	/** How many cubes the area holds, {@link Long#MAX_VALUE} if more (the spans' product can pass 2^63). */
	public long cubeCount() {
		return times(times(span(min.x(), max.x()), span(min.y(), max.y())), span(min.z(), max.z()));
	}

	/** Whether the area holds more cubes than {@code /forceload} forces at once. */
	public boolean tooBig() {
		return cubeCount() > MAX_CUBES;
	}

	/** Whether {@code cube} is in the area. */
	public boolean contains(Cube cube) {
		return cube.x() >= min.x() && cube.x() <= max.x() && cube.y() >= min.y() && cube.y() <= max.y()
				&& cube.z() >= min.z() && cube.z() <= max.z();
	}

	/**
	 * Every cube of the area, X outermost, then Y, then Z.
	 *
	 * @throws IllegalStateException if the area is {@link #tooBig()}
	 */
	public List<Cube> cubes() {
		if (tooBig()) {
			throw new IllegalStateException(cubeCount() + " cubes is more than " + MAX_CUBES);
		}
		List<Cube> cubes = new ArrayList<>((int) cubeCount());
		// Counted by offsets, so a box that ends at Long.MAX_VALUE does not wrap.
		for (long dx = 0; dx < span(min.x(), max.x()); dx++) {
			for (long dy = 0; dy < span(min.y(), max.y()); dy++) {
				for (long dz = 0; dz < span(min.z(), max.z()); dz++) {
					cubes.add(new Cube(min.x() + dx, min.y() + dy, min.z() + dz));
				}
			}
		}
		return cubes;
	}

	/** {@code from} to {@code to} inclusive, {@link Long#MAX_VALUE} where the difference wraps. */
	private static long span(long from, long to) {
		long span = to - from + 1;
		return span <= 0 ? Long.MAX_VALUE : span;
	}

	private static long times(long a, long b) {
		return a > Long.MAX_VALUE / b ? Long.MAX_VALUE : a * b;
	}
}
