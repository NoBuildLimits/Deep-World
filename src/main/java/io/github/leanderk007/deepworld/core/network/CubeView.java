/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.core.network;

/**
 * Which cubes a player sees (Step 1.6, "Vertical view distance"; everything-cubic step 19, Q8: the view is 3D).
 *
 * <p>Across, the X/Zs vanilla tracks for a player: those within the view distance of the player's X/Z, with a margin of
 * two (vanilla's {@code ChunkTrackingView#isWithinDistance} with neighbours). Up and down, the cubes within the vertical
 * view distance of the cube the player is in (the view distance, unless the world's settings say otherwise:
 * {@code core.world.WorldSettings#verticalView}), plus one, as the X/Zs a player is sent reach one beyond the view distance
 * across. The server sends exactly these cubes; the client keeps exactly these. Every X/Z the view reaches holds cubes
 * of it, so the view holds a cube at an X/Z exactly while it reaches that X/Z.
 */
public final class CubeView {

	/** Vanilla's margin around the view distance for the X/Zs a player is sent ({@code includeNeighbors}). */
	private static final long ACROSS_MARGIN = 2;

	private CubeView() {
	}

	/** How many cubes above and below the player's own a vertical view distance reaches. */
	public static long reach(int verticalDistance) {
		return verticalDistance + 1L;
	}

	/** Whether cube {@code sectionY} is seen from cube {@code centreY} at {@code verticalDistance}; never at a negative distance. */
	public static boolean contains(long centreY, int verticalDistance, long sectionY) {
		return verticalDistance >= 0 && Math.abs(sectionY - centreY) <= reach(verticalDistance);
	}

	/**
	 * Whether X/Z {@code chunkX}, {@code chunkZ} is seen from X/Z {@code centreX}, {@code centreZ} at {@code viewDistance}:
	 * vanilla's rule for the X/Zs a player is sent. Never at a negative distance.
	 */
	public static boolean containsAcross(long centreX, long centreZ, int viewDistance, long chunkX, long chunkZ) {
		if (viewDistance < 0) {
			return false;
		}
		long deltaX = Math.max(0, Math.abs(chunkX - centreX) - ACROSS_MARGIN);
		long deltaZ = Math.max(0, Math.abs(chunkZ - centreZ) - ACROSS_MARGIN);
		// Within the view distance of each other the squares are small; farther apart they are never compared.
		if (deltaX >= viewDistance || deltaZ >= viewDistance) {
			return false;
		}
		return deltaX * deltaX + deltaZ * deltaZ < (long) viewDistance * viewDistance;
	}

	/**
	 * Whether cube {@code x}, {@code y}, {@code z} is seen from cube {@code centreX}, {@code centreY}, {@code centreZ} at
	 * {@code viewDistance} across and {@code verticalDistance} up and down.
	 */
	public static boolean contains(long centreX, long centreY, long centreZ, int viewDistance, int verticalDistance, long x, long y, long z) {
		return containsAcross(centreX, centreZ, viewDistance, x, z) && contains(centreY, verticalDistance, y);
	}

	/** The lowest cube seen. */
	public static long min(long centreY, int verticalDistance) {
		return centreY - reach(verticalDistance);
	}

	/** The highest cube seen. */
	public static long max(long centreY, int verticalDistance) {
		return centreY + reach(verticalDistance);
	}
}
