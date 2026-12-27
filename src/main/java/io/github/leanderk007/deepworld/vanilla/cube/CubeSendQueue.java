/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.vanilla.cube;

import java.util.function.LongPredicate;
import java.util.function.LongUnaryOperator;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;

/**
 * The cubes ({@code SectionPos} longs) waiting to be sent to one player. They are ranked each time some are taken, as
 * the player moves and turns meanwhile ({@code core.network.LoadOrder}): one pass over the queue, no sorting. Server
 * thread only.
 */
final class CubeSendQueue {

	/** Ranks from 0; any higher one counts as the last. */
	private static final int RANKS = 128;

	private final LongLinkedOpenHashSet waiting = new LongLinkedOpenHashSet();

	/** Adds {@code cube} behind those of its rank, unless it waits already. */
	void add(long cube) {
		waiting.add(cube);
	}

	void remove(long cube) {
		waiting.remove(cube);
	}

	boolean isEmpty() {
		return waiting.isEmpty();
	}

	void clear() {
		waiting.clear();
	}

	/**
	 * Takes the cubes to send now, lowest rank first, the longest waiting first among equals: every cube of rank
	 * {@code atOnce} or lower, and others up to {@code budget} in all. Cubes {@code wanted} refuses leave the queue.
	 */
	long[] take(int budget, int atOnce, LongPredicate wanted, LongUnaryOperator rank) {
		if (waiting.isEmpty()) {
			return new long[0];
		}
		LongArrayList[] ranks = new LongArrayList[RANKS];
		for (LongIterator cubes = waiting.iterator(); cubes.hasNext(); ) {
			long cube = cubes.nextLong();
			if (!wanted.test(cube)) {
				cubes.remove();
				continue;
			}
			int at = (int) Math.clamp(rank.applyAsLong(cube), 0, RANKS - 1);
			if (ranks[at] == null) {
				ranks[at] = new LongArrayList();
			}
			ranks[at].add(cube);
		}
		LongArrayList taken = new LongArrayList();
		for (int at = 0; at < RANKS && (at <= atOnce || taken.size() < budget); at++) {
			if (ranks[at] != null) {
				int count = at <= atOnce ? ranks[at].size() : Math.min(ranks[at].size(), budget - taken.size());
				taken.addElements(taken.size(), ranks[at].elements(), 0, count);
			}
		}
		taken.forEach(waiting::remove);
		return taken.toLongArray();
	}
}
