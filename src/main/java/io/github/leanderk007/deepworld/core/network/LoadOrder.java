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
 * The order cubes reach a player in (user, 10 December 2026): in shells around the player's cube, nearest first, with
 * what the player looks at before what lies behind. The cubes around the player ({@link #AT_ONCE}) go before either.
 *
 * <p>A rank is a number to sort by, lowest first. The look is the player's look direction, of length 1.
 */
public final class LoadOrder {

	/** The shells around the player that go first wherever the player looks: the player stands and falls on them. */
	public static final int AT_ONCE = 2;

	/** Added to the rank of what is not in view: more than the farthest shell of any view (view distance 32, plus one). */
	private static final long BEHIND = 64;
	/** The cosine of 60 degrees: what a wide screen shows at Minecraft's default field of view, with room to spare. */
	private static final double IN_VIEW = 0.5;
	/** A look whose horizontal part is shorter (60 degrees up or down) shows as much of one side as of the other. */
	private static final double LEVEL_LOOK = 0.5;

	private LoadOrder() {
	}

	/** The shell of a cube at this distance from the player's, in cubes: the largest of the three distances. */
	public static long shell(long dx, long dy, long dz) {
		return Math.max(Math.abs(dy), Math.max(Math.abs(dx), Math.abs(dz)));
	}

	/** The rank of the cube at this distance from the player's, in cubes; below 128 anywhere in a view. */
	public static long cube(long dx, long dy, long dz, double lookX, double lookY, double lookZ) {
		long shell = shell(dx, dy, dz);
		if (shell <= AT_ONCE) {
			return shell;
		}
		double ahead = dx * lookX + dy * lookY + dz * lookZ;
		double distance = Math.sqrt((double) dx * dx + (double) dy * dy + (double) dz * dz);
		// One cube's grace: a cube whose middle is just out of view may reach into it.
		return ahead + 1 >= IN_VIEW * distance ? shell : shell + BEHIND;
	}

	/** The rank of the X/Z at this distance from the player's: as a cube's, by its ring and where the player faces. */
	public static long column(long dx, long dz, double lookX, double lookZ) {
		double length = Math.sqrt(lookX * lookX + lookZ * lookZ);
		return length < LEVEL_LOOK ? shell(dx, 0, dz) : cube(dx, 0, dz, lookX / length, 0, lookZ / length);
	}
}
