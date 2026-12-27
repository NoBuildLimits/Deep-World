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

import java.util.function.LongToIntFunction;

import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;

import net.minecraft.server.level.SectionTracker;

/**
 * One kind of ticket level (loading or simulation) of one dimension's cubes, in three dimensions:
 * vanilla's {@code SectionTracker}, as {@code PoiManager}'s distance tracker uses it, over 16×16×16
 * sections. A cube's level is the lowest of its sources' levels plus its Chebyshev distance from
 * them in cubes, vertical distance counting like horizontal (Goal 3, "Residency"); this is
 * {@code core.chunk.CubeResidency#cubeLevel}, kept up to date incrementally instead of recomputed.
 *
 * <p>Levels at or above {@code absent} are not stored and read as {@code absent}, so memory is the
 * cubes within reach of a source, never the height of the dimension. Server thread only, as
 * vanilla's chunk trackers.
 */
public final class CubeLevels extends SectionTracker {

	/** Told when a cube's level changes. */
	@FunctionalInterface
	public interface Listener {
		void levelChanged(long sectionPos, int oldLevel, int newLevel);
	}

	private final int absent;
	private final LongToIntFunction sourceLevel;
	private final Listener listener;
	private final Long2ByteOpenHashMap levels = new Long2ByteOpenHashMap();

	/**
	 * @param absent      the level meaning "no ticket reaches this cube"; below 127
	 * @param sourceLevel the tickets' own level at a cube ({@code SectionPos} long), or {@code absent}
	 * @param listener    told of every level change
	 */
	public CubeLevels(int absent, LongToIntFunction sourceLevel, Listener listener) {
		super(absent + 1, 16, 256);
		if (absent < 1 || absent > 126) {
			throw new IllegalArgumentException("absent level " + absent);
		}
		this.absent = absent;
		this.sourceLevel = sourceLevel;
		this.listener = listener;
		this.levels.defaultReturnValue((byte) absent);
	}

	/** The level meaning "no ticket reaches this cube". */
	public int absent() {
		return absent;
	}

	/** The level of cube {@code sectionPos} ({@code SectionPos} long); {@link #absent()} if no ticket reaches it. */
	public int level(long sectionPos) {
		return levels.get(sectionPos);
	}

	/** Number of cubes some ticket reaches. */
	public int size() {
		return levels.size();
	}

	/** The cubes some ticket reaches ({@code SectionPos} longs). */
	public LongIterator cubes() {
		return levels.keySet().iterator();
	}

	/** The tickets at cube {@code sectionPos} changed: its level from them is recomputed (on the next run). */
	public void sourceChanged(long sectionPos) {
		update(sectionPos, sourceLevel.applyAsInt(sectionPos), false);
	}

	/** Runs every pending update. */
	public void runAllUpdates() {
		runUpdates(Integer.MAX_VALUE);
	}

	@Override
	protected int getLevelFromSource(long to) {
		return sourceLevel.applyAsInt(to);
	}

	@Override
	protected int getLevel(long node) {
		return levels.get(node);
	}

	@Override
	protected void setLevel(long node, int level) {
		int stored = Math.min(level, absent);
		int old = stored >= absent ? levels.remove(node) : levels.put(node, (byte) stored);
		if (old != stored) {
			listener.levelChanged(node, old, stored);
		}
	}
}
