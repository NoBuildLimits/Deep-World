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

import io.github.leanderk007.deepworld.core.world.VerticalExtent;

import java.util.Arrays;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * The shape of a chunk in memory (everything-cubic step 7): every 16×16×16
 * section of the extent is a sparse cube in a {@link SectionColumn}, each one
 * {@link SectionColumn.State#ABSENT absent},
 * {@link SectionColumn.State#STORED stored} or
 * {@link SectionColumn.State#LOADED loaded}, and only present ones cost
 * anything. A cube is born empty: absent until something writes to it.
 *
 * <p>Optionally a <em>dense window</em> covers a range of the extent with an
 * array, for a generation worker: vanilla's pipeline runs as a temporary job
 * over the generated range of one X/Z (Q1) and indexes an array. Inside the
 * window the array is the caller's and is what counts: a slot holding
 * {@code null} is absent, any other slot is loaded, and a window cube is never
 * only stored. This class indexes the array and never replaces it.
 * {@link #closeWindow()} ends the job's view: the window's cubes become sparse
 * cubes like every other.
 *
 * <p>Since everything-cubic step 8 only a generation job's chunk (a
 * proto-chunk) has a window, over the generated range (vanilla's height); a
 * level chunk has none and holds every cube sparsely.
 *
 * <p>Thread-safety: the sparse cubes are the {@link SectionColumn}'s (its own
 * lock); the window's array is as safe as the caller's use of it, as vanilla's
 * is. The window itself is read once per call (a volatile field), so a
 * {@link #closeWindow()} on another thread is seen as a whole.
 *
 * <p>Plain Java, no Minecraft.
 *
 * @param <S> the type of a section in memory
 */
public final class ChunkShape<S> {

	/** A dense window: {@code sections} has one slot per section of {@code range}, lowest first. */
	private record Window<S>(VerticalExtent range, S[] sections) {

		boolean contains(long sectionY) {
			return range.containsSection(sectionY);
		}

		int index(long sectionY) {
			return (int) (sectionY - range.minSectionY());
		}
	}

	private final VerticalExtent extent;
	private final SectionColumn<S> cubes;
	/** The dense window, or {@code null} once closed or if there never was one. */
	private volatile Window<S> window;

	/**
	 * A chunk with every cube sparse and absent.
	 *
	 * @param loader reads a stored cube on first access
	 */
	public ChunkShape(VerticalExtent extent, SectionColumn.Loader<S> loader) {
		this.extent = Objects.requireNonNull(extent, "extent");
		this.cubes = new SectionColumn<>(extent, loader);
	}

	/**
	 * A chunk with a dense window over {@code window}; every other cube is
	 * sparse and absent.
	 *
	 * @param windowSections the window's sections, lowest first, one slot per section of {@code window}
	 * @param loader         reads a stored sparse cube on first access
	 * @throws IllegalArgumentException if the window is not inside the extent
	 *         or the array does not have one slot per window section
	 */
	public ChunkShape(VerticalExtent extent, VerticalExtent window, S[] windowSections, SectionColumn.Loader<S> loader) {
		this(extent, loader);
		Objects.requireNonNull(window, "window");
		if (!extent.contains(window)) {
			throw new IllegalArgumentException(window + " is not inside " + extent);
		}
		if (windowSections.length != window.sectionCount()) {
			throw new IllegalArgumentException("a window of " + window.sectionCount() + " sections in an array of " + windowSections.length);
		}
		this.window = new Window<>(window, windowSections);
	}

	/** What the dimension addresses. */
	public VerticalExtent extent() {
		return extent;
	}

	/** Whether the chunk has a dense window. */
	public boolean hasWindow() {
		return window != null;
	}

	/** The dense window's range, or {@code null} if there is none. */
	public VerticalExtent window() {
		Window<S> w = window;
		return w == null ? null : w.range;
	}

	/** The dense window's array, or {@code null} if there is none. */
	public S[] windowSections() {
		Window<S> w = window;
		return w == null ? null : w.sections;
	}

	/** Whether section {@code sectionY} lies in the dense window; {@code false} if there is none. */
	public boolean inWindow(long sectionY) {
		Window<S> w = window;
		return w != null && w.contains(sectionY);
	}

	/**
	 * The sparse cubes: every cube outside the dense window (all of them once
	 * it is closed). Only section Ys outside the window may be given to it.
	 */
	public SectionColumn<S> cubes() {
		return cubes;
	}

	/**
	 * Ends the dense window: its present cubes become loaded sparse cubes and
	 * the array is no longer read or written. The caller must stop writing to
	 * the array before. Does nothing if there is no window.
	 */
	public void closeWindow() {
		Window<S> w = window;
		if (w == null) {
			return;
		}
		// Into the sparse cubes first, then drop the window: a reader on another thread finds each cube in one or the other.
		for (int i = 0; i < w.sections.length; i++) {
			S section = w.sections[i];
			if (section != null) {
				cubes.put(w.range.minSectionY() + i, section);
			}
		}
		window = null;
	}

	/**
	 * The state of cube {@code sectionY}.
	 *
	 * @throws IllegalArgumentException if it lies outside the extent
	 */
	public SectionColumn.State state(long sectionY) {
		Window<S> w = window;
		if (w != null && w.contains(sectionY)) {
			return w.sections[w.index(sectionY)] == null ? SectionColumn.State.ABSENT : SectionColumn.State.LOADED;
		}
		return cubes.state(sectionY);
	}

	/**
	 * Cube {@code sectionY} if it is in memory, else {@code null}; never loads.
	 *
	 * @throws IllegalArgumentException if it lies outside the extent
	 */
	public S getIfLoaded(long sectionY) {
		Window<S> w = window;
		if (w != null && w.contains(sectionY)) {
			return w.sections[w.index(sectionY)];
		}
		return cubes.getIfLoaded(sectionY);
	}

	/**
	 * Cube {@code sectionY}, brought into memory if it is only stored;
	 * {@code null} if it is absent.
	 *
	 * @throws IllegalArgumentException if it lies outside the extent
	 */
	public S load(long sectionY) {
		Window<S> w = window;
		if (w != null && w.contains(sectionY)) {
			return w.sections[w.index(sectionY)];
		}
		return cubes.load(sectionY);
	}

	/**
	 * Cube {@code sectionY}, which exists afterwards: loaded if stored, made by
	 * {@code factory} if absent (a cube is born empty, so the factory makes an
	 * empty one).
	 *
	 * @throws IllegalArgumentException if it lies outside the extent
	 */
	public S loadOrCreate(long sectionY, Supplier<? extends S> factory) {
		Window<S> w = window;
		if (w != null && w.contains(sectionY)) {
			int index = w.index(sectionY);
			S section = w.sections[index];
			if (section == null) {
				section = Objects.requireNonNull(factory.get(), "the factory made no section");
				w.sections[index] = section;
			}
			return section;
		}
		return cubes.loadOrCreate(sectionY, factory);
	}

	/**
	 * Puts {@code section} in memory as cube {@code sectionY}, replacing
	 * whatever was there.
	 *
	 * @throws IllegalArgumentException if it lies outside the extent
	 */
	public void put(long sectionY, S section) {
		Objects.requireNonNull(section, "section");
		Window<S> w = window;
		if (w != null && w.contains(sectionY)) {
			w.sections[w.index(sectionY)] = section;
			return;
		}
		cubes.put(sectionY, section);
	}

	/**
	 * Takes cube {@code sectionY} out of memory; it is stored afterwards, so
	 * the caller must have saved it.
	 *
	 * @return the cube that was in memory, or {@code null} if none was
	 * @throws IllegalArgumentException if it lies outside the extent or in the
	 *         dense window (a window cube is never only stored)
	 */
	public S unload(long sectionY) {
		return cubes.unload(requireOutsideWindow(sectionY));
	}

	/**
	 * Records that cube {@code sectionY} exists in storage.
	 *
	 * @throws IllegalArgumentException if it lies outside the extent or in the dense window
	 */
	public void markStored(long sectionY) {
		cubes.markStored(requireOutsideWindow(sectionY));
	}

	/**
	 * Makes cube {@code sectionY} absent: neither stored nor in memory.
	 *
	 * @return the cube that was in memory, or {@code null} if none was
	 * @throws IllegalArgumentException if it lies outside the extent
	 */
	public S remove(long sectionY) {
		Window<S> w = window;
		if (w != null && w.contains(sectionY)) {
			int index = w.index(sectionY);
			S section = w.sections[index];
			w.sections[index] = null;
			return section;
		}
		return cubes.remove(sectionY);
	}

	private long requireOutsideWindow(long sectionY) {
		if (inWindow(sectionY)) {
			throw new IllegalArgumentException("cube " + sectionY + " lies in the dense window " + window());
		}
		return sectionY;
	}

	/**
	 * The highest cube strictly below {@code sectionY} that is present (stored
	 * or loaded), window or not, or {@link SectionColumn#NONE}. {@code sectionY}
	 * may lie outside the extent.
	 */
	public long nextPresentBelow(long sectionY) {
		long best = cubes.nextPresentBelow(sectionY);
		Window<S> w = window;
		if (w != null) {
			long from = Math.min(sectionY - 1, w.range.maxSectionY());
			for (long y = from; y >= w.range.minSectionY(); y--) {
				if (w.sections[w.index(y)] != null) {
					return Math.max(best, y);
				}
			}
		}
		return best;
	}

	/**
	 * The lowest cube strictly above {@code sectionY} that is present (stored
	 * or loaded), window or not, or {@link SectionColumn#NONE}. {@code sectionY}
	 * may lie outside the extent.
	 */
	public long nextPresentAbove(long sectionY) {
		long sparseAbove = cubes.nextPresentAbove(sectionY);
		Window<S> w = window;
		if (w != null) {
			long from = Math.max(sectionY + 1, w.range.minSectionY());
			for (long y = from; y <= w.range.maxSectionY(); y++) {
				if (w.sections[w.index(y)] != null) {
					return sparseAbove == SectionColumn.NONE ? y : Math.min(sparseAbove, y);
				}
			}
		}
		return sparseAbove;
	}

	/** The highest present cube of the chunk, or {@link SectionColumn#NONE}. */
	public long highestPresent() {
		return nextPresentBelow(extent.maxSectionY() + 1);
	}

	/** The lowest present cube of the chunk, or {@link SectionColumn#NONE}. */
	public long lowestPresent() {
		return nextPresentAbove(extent.minSectionY() - 1);
	}

	/**
	 * The present cube Ys from {@code fromSectionY} to {@code toSectionY}, both
	 * inclusive, in ascending order, window or not: a copy. Empty if
	 * {@code fromSectionY} is above {@code toSectionY}. Either bound may lie
	 * outside the extent.
	 */
	public long[] presentIn(long fromSectionY, long toSectionY) {
		long[] sparse = cubes.presentIn(fromSectionY, toSectionY);
		Window<S> w = window;
		if (w == null || fromSectionY > toSectionY) {
			return sparse;
		}
		long from = Math.max(fromSectionY, w.range.minSectionY());
		long to = Math.min(toSectionY, w.range.maxSectionY());
		long[] out = Arrays.copyOf(sparse, sparse.length + (int) Math.max(0, to - from + 1));
		int n = sparse.length;
		for (long y = from; y <= to; y++) {
			if (w.sections[w.index(y)] != null) {
				out[n++] = y;
			}
		}
		out = Arrays.copyOf(out, n);
		Arrays.sort(out);
		return out;
	}

	/**
	 * The quart (4-block) Y whose biomes a position at quart Y {@code quartY}
	 * has when its cube's own biomes were never set: outside the generated range, its
	 * top layer above it and its bottom layer below it (Goal 3,
	 * "Biomes outside the band"); inside, itself.
	 */
	public static long biomeQuartY(VerticalExtent generatedRange, long quartY) {
		long lowest = generatedRange.minBlockY() >> 2;
		long highest = generatedRange.maxBlockY() >> 2;
		return Math.max(lowest, Math.min(highest, quartY));
	}

	@Override
	public String toString() {
		return "ChunkShape[" + extent + ", window " + window() + ", " + cubes.presentCount() + " sparse present]";
	}
}
