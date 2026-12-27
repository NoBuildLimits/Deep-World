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

import io.github.leanderk007.deepworld.core.coord.DeepPos;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.LongPredicate;

/**
 * The six faces of a 16×16×16 section (cube) and the blocks on both sides of each, for the light check at the edges
 * of a cube that came back from storage with its stored light (decision Q15, 9 December 2026: the server rechecks
 * edges). The stored light is trusted inside the cube; only where it meets its neighbours is it checked again.
 */
public final class CubeEdges {

	/** A face of a cube, by the offset of the neighbour behind it. */
	public enum Face {
		DOWN(0, -1, 0), UP(0, 1, 0), NORTH(0, 0, -1), SOUTH(0, 0, 1), WEST(-1, 0, 0), EAST(1, 0, 0);

		public final int dx;
		public final int dy;
		public final int dz;

		Face(int dx, int dy, int dz) {
			this.dx = dx;
			this.dy = dy;
			this.dz = dz;
		}

		/** The face of cube {@code from} that touches cube {@code to}, or {@code null} if they do not share a face. */
		public static Face between(long fromX, long fromY, long fromZ, long toX, long toY, long toZ) {
			for (Face face : values()) {
				if (toX - fromX == face.dx && toY - fromY == face.dy && toZ - fromZ == face.dz) {
					return face;
				}
			}
			return null;
		}
	}

	/** Receives a block position. */
	@FunctionalInterface
	public interface BlockConsumer {
		void accept(long x, long y, long z);
	}

	private CubeEdges() {
	}

	/**
	 * Calls {@code consumer} with the 256 blocks of cube ({@code sectionX}, {@code sectionY}, {@code sectionZ}) on
	 * {@code face} and the 256 blocks of the neighbour that touch them: 512 positions, minus those outside the
	 * addressable range (the edge of the key's range has no neighbour).
	 */
	public static void forEachFaceBlock(long sectionX, long sectionY, long sectionZ, Face face, BlockConsumer consumer) {
		long minX = sectionX << 4;
		long minY = sectionY << 4;
		long minZ = sectionZ << 4;
		// The layer inside the cube on that face, and the neighbour's layer next to it.
		long inner = face.dx + face.dy + face.dz < 0 ? 0 : 15;
		long step = face.dx + face.dy + face.dz;
		for (long side = 0; side <= 1; side++) {
			long layer = inner + side * step;
			for (long a = 0; a < 16; a++) {
				for (long b = 0; b < 16; b++) {
					long x;
					long y;
					long z;
					if (face.dx != 0) {
						x = minX + layer;
						y = minY + a;
						z = minZ + b;
					} else if (face.dy != 0) {
						x = minX + a;
						y = minY + layer;
						z = minZ + b;
					} else {
						x = minX + a;
						y = minY + b;
						z = minZ + layer;
					}
					if (DeepPos.isAddressable(x, y, z)) {
						consumer.accept(x, y, z);
					}
				}
			}
		}
	}

	/**
	 * The one level a light layer ({@code data}: 2048 bytes, two 4-bit levels each) holds at every position, or -1 if
	 * its levels differ.
	 */
	public static int uniformNibble(byte[] data) {
		byte first = data[0];
		if ((first & 15) != ((first >> 4) & 15)) {
			return -1;
		}
		for (byte b : data) {
			if (b != first) {
				return -1;
			}
		}
		return first & 15;
	}

	/**
	 * Faces whose neighbouring column is not there yet, by that column: the cubes waiting on it (as vanilla, light
	 * does not cross into a column that is missing; the face is checked once it arrives). Keys are opaque longs (the
	 * caller's packed column and cube positions). Not thread-safe: one thread (the server's light thread) owns it.
	 */
	public static final class Pending {
		private final Map<Long, Set<Long>> waitingByColumn = new HashMap<>();

		/** Cube {@code cube} waits for column {@code column}. */
		public void await(long column, long cube) {
			waitingByColumn.computeIfAbsent(column, key -> new LinkedHashSet<>()).add(cube);
		}

		/** Column {@code column} arrived: the cubes that waited for it, in the order they started waiting; none wait any more. */
		public long[] arrive(long column) {
			Set<Long> waiting = waitingByColumn.remove(column);
			return waiting == null ? new long[0] : waiting.stream().mapToLong(Long::longValue).toArray();
		}

		/** Cube {@code cube} no longer waits for column {@code column} (it left memory). */
		public void forget(long column, long cube) {
			Set<Long> waiting = waitingByColumn.get(column);
			if (waiting != null && waiting.remove(cube) && waiting.isEmpty()) {
				waitingByColumn.remove(column);
			}
		}

		/** The cubes {@code leaving} accepts no longer wait for column {@code column}. */
		public void forgetIf(long column, LongPredicate leaving) {
			Set<Long> waiting = waitingByColumn.get(column);
			if (waiting != null && waiting.removeIf(cube -> leaving.test(cube)) && waiting.isEmpty()) {
				waitingByColumn.remove(column);
			}
		}

		/** The number of cubes waiting, over all columns (a cube waiting for two columns counts twice). */
		public int size() {
			int size = 0;
			for (Set<Long> waiting : waitingByColumn.values()) {
				size += waiting.size();
			}
			return size;
		}
	}
}
