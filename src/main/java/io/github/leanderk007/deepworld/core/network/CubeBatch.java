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
 * How many cubes one batch to a player holds. Vanilla paces its chunk packets by what the client reports it can take,
 * in columns a tick; a batch of cubes keeps that pace, {@value #PER_COLUMN} cubes counting as one column.
 */
public final class CubeBatch {

	/** Cubes that count as one column: the overworld's generated height. */
	public static final int PER_COLUMN = 24;
	/** The most in one tick over a memory connection, which vanilla does not pace: vanilla's most columns a tick, 64. */
	private static final int MEMORY = 64 * PER_COLUMN;

	private CubeBatch() {
	}

	/** The cubes the next batch may hold, with {@code quota} columns to send; 0 if there is to be no batch yet. */
	public static int cubes(float quota, boolean memoryConnection) {
		if (quota < 1) {
			return 0;
		}
		return memoryConnection ? MEMORY : (int) (quota * PER_COLUMN);
	}

	/** How many columns a batch of {@code cubes} counts as, for the client's report. */
	public static int columns(int cubes) {
		return (cubes + PER_COLUMN - 1) / PER_COLUMN;
	}
}
