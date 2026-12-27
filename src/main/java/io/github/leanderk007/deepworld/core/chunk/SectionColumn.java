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

import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Supplier;

/**
 * The 16×16×16 sections of one chunk, by section Y: DeepWorld's owner of a
 * chunk's sections in memory.
 *
 * <p>Each section Y of the column's {@link VerticalExtent} is in one of three
 * states:
 * <ul>
 *   <li>{@link State#ABSENT}: nothing is stored and nothing is in memory. Such a
 *       section costs nothing here; what it holds (all air) is for the caller
 *       to know.
 *   <li>{@link State#STORED}: the section exists in storage but is not in
 *       memory. The column's {@link Loader} brings it in on first access.
 *   <li>{@link State#LOADED}: the section is in memory.
 * </ul>
 *
 * <p>Sparse, with no bound baked in (the third scaling rule of DW-047): the
 * sections live in a map keyed by {@code long} section Y, never in an array or
 * at an {@code int} offset, and every count is a {@code long}. Only present
 * sections take space, so a column of the key's 2^33 sections costs what its
 * present sections cost. Navigation ({@link #lowestPresent},
 * {@link #nextPresentBelow}, {@link #presentIn}, …) moves between present
 * sections without visiting the absent ones in between, which is what a
 * caller walking a column (light, heightmaps) needs at the key's size.
 *
 * <p>The last loaded section asked for is remembered (everything-cubic step 7),
 * so repeated {@link #getIfLoaded} calls for one section, the common case of a
 * caller working inside one cube, skip the lock and the map.
 *
 * <p>Thread-safe: every method holds the column's lock, and a section is
 * loaded at most once however many threads ask for it at the same time. The
 * remembered section is set and cleared only under that lock and read without
 * it (a volatile field), so a reader sees it as it was at some moment, never a
 * section that was already taken out of memory when it looked. The
 * {@link Loader} (and the factory of {@link #loadOrCreate}) runs under that
 * lock, so it must not wait for another thread that may need this column.
 * The sections themselves are the caller's: this class only owns which ones
 * exist and which are in memory.
 *
 * <p>Plain Java, no Minecraft or loader dependency.
 *
 * @param <S> the type of a section in memory
 */
public final class SectionColumn<S> {

	/** What is known about one section Y. */
	public enum State {
		/** Not stored and not in memory. */
		ABSENT,
		/** Stored, not in memory: the loader brings it in on first access. */
		STORED,
		/** In memory. */
		LOADED
	}

	/** Brings a stored section into memory. */
	@FunctionalInterface
	public interface Loader<S> {
		/**
		 * Reads section {@code sectionY}, which the column knows to be stored.
		 * Must not return {@code null}; may throw, in which case the section
		 * stays {@link State#STORED} and the next access tries again.
		 */
		S load(long sectionY);
	}

	/**
	 * Returned by the navigation methods when there is no such section. Outside
	 * every extent: the key's lowest section Y is −2^32, this is −2^63.
	 */
	public static final long NONE = Long.MIN_VALUE;

	/** A present section: {@code section} is {@code null} while it is only stored. */
	private static final class Slot<S> {
		private S section;
	}

	/** The last loaded section asked for: immutable, so one volatile read sees both fields together. */
	private record Last<S>(long sectionY, S section) {
	}

	private final VerticalExtent extent;
	private final Loader<S> loader;
	/** Present sections only; guarded by {@code this}. */
	private final NavigableMap<Long, Slot<S>> slots = new TreeMap<>();
	/** Present sections, counted as a {@code long}; guarded by {@code this}. */
	private long presentCount;
	/** Loaded sections, counted as a {@code long}; guarded by {@code this}. */
	private long loadedCount;
	/** The last loaded section asked for, or {@code null}; written under {@code this}, read without it. */
	private volatile Last<S> last;

	/**
	 * An empty column: every section of {@code extent} is {@link State#ABSENT}.
	 *
	 * @param loader reads a stored section on first access
	 */
	public SectionColumn(VerticalExtent extent, Loader<S> loader) {
		this.extent = Objects.requireNonNull(extent, "extent");
		this.loader = Objects.requireNonNull(loader, "loader");
	}

	/** The section Ys this column can hold. */
	public VerticalExtent extent() {
		return extent;
	}

	/**
	 * The state of section {@code sectionY}.
	 *
	 * @throws IllegalArgumentException if it lies outside the extent
	 */
	public synchronized State state(long sectionY) {
		Slot<S> slot = slots.get(extent.requireSection(sectionY));
		if (slot == null) {
			return State.ABSENT;
		}
		return slot.section == null ? State.STORED : State.LOADED;
	}

	/**
	 * Section {@code sectionY} if it is in memory, else {@code null}. Never loads.
	 *
	 * @throws IllegalArgumentException if it lies outside the extent
	 */
	public S getIfLoaded(long sectionY) {
		Last<S> remembered = last;
		if (remembered != null && remembered.sectionY == sectionY) {
			return remembered.section;
		}
		synchronized (this) {
			Slot<S> slot = slots.get(extent.requireSection(sectionY));
			if (slot == null || slot.section == null) {
				return null;
			}
			remember(sectionY, slot.section);
			return slot.section;
		}
	}

	/** Remembers {@code section} as section {@code sectionY}; caller holds {@code this}. */
	private void remember(long sectionY, S section) {
		last = new Last<>(sectionY, section);
	}

	/** Forgets the remembered section if it is section {@code sectionY}; caller holds {@code this}. */
	private void forget(long sectionY) {
		Last<S> remembered = last;
		if (remembered != null && remembered.sectionY == sectionY) {
			last = null;
		}
	}

	/**
	 * Section {@code sectionY}, brought into memory by the loader if it is only
	 * stored; {@code null} if it is absent.
	 *
	 * @throws IllegalArgumentException if it lies outside the extent
	 * @throws IllegalStateException if the loader returns {@code null}
	 */
	public synchronized S load(long sectionY) {
		Slot<S> slot = slots.get(extent.requireSection(sectionY));
		if (slot == null) {
			return null;
		}
		return loadInto(slot, sectionY);
	}

	/**
	 * Section {@code sectionY}, which exists afterwards: loaded if it is only
	 * stored, made by {@code factory} if it is absent (and then
	 * {@link State#LOADED}). The factory is called at most once, and only for an
	 * absent section.
	 *
	 * @throws IllegalArgumentException if it lies outside the extent
	 * @throws IllegalStateException if the loader or the factory returns {@code null}
	 */
	public synchronized S loadOrCreate(long sectionY, Supplier<? extends S> factory) {
		Slot<S> slot = slots.get(extent.requireSection(sectionY));
		if (slot != null) {
			return loadInto(slot, sectionY);
		}
		S created = factory.get();
		if (created == null) {
			throw new IllegalStateException("the factory made no section for section Y " + sectionY);
		}
		slot = new Slot<>();
		slot.section = created;
		slots.put(sectionY, slot);
		presentCount++;
		loadedCount++;
		remember(sectionY, created);
		return created;
	}

	private S loadInto(Slot<S> slot, long sectionY) {
		if (slot.section == null) {
			S loaded = loader.load(sectionY);
			if (loaded == null) {
				throw new IllegalStateException("the loader returned no section for stored section Y " + sectionY);
			}
			slot.section = loaded;
			loadedCount++;
		}
		remember(sectionY, slot.section);
		return slot.section;
	}

	/**
	 * Puts {@code section} in memory as section {@code sectionY}, replacing
	 * whatever was there; it is {@link State#LOADED} afterwards.
	 *
	 * @throws IllegalArgumentException if it lies outside the extent
	 */
	public synchronized void put(long sectionY, S section) {
		Objects.requireNonNull(section, "section");
		Slot<S> slot = slots.get(extent.requireSection(sectionY));
		if (slot == null) {
			slot = new Slot<>();
			slots.put(sectionY, slot);
			presentCount++;
		}
		if (slot.section == null) {
			loadedCount++;
		}
		slot.section = section;
		remember(sectionY, section);
	}

	/**
	 * Records that section {@code sectionY} exists in storage. An absent section
	 * becomes {@link State#STORED}; a stored or loaded one is left as it is.
	 *
	 * @throws IllegalArgumentException if it lies outside the extent
	 */
	public synchronized void markStored(long sectionY) {
		if (!slots.containsKey(extent.requireSection(sectionY))) {
			slots.put(sectionY, new Slot<>());
			presentCount++;
		}
	}

	/**
	 * Takes section {@code sectionY} out of memory; it is {@link State#STORED}
	 * afterwards, so the caller must have saved it. A stored or absent section
	 * is left as it is.
	 *
	 * @return the section that was in memory, or {@code null} if none was
	 * @throws IllegalArgumentException if it lies outside the extent
	 */
	public synchronized S unload(long sectionY) {
		Slot<S> slot = slots.get(extent.requireSection(sectionY));
		if (slot == null || slot.section == null) {
			return null;
		}
		S section = slot.section;
		slot.section = null;
		loadedCount--;
		forget(sectionY);
		return section;
	}

	/**
	 * Makes section {@code sectionY} {@link State#ABSENT}: neither stored nor in
	 * memory.
	 *
	 * @return the section that was in memory, or {@code null} if none was
	 * @throws IllegalArgumentException if it lies outside the extent
	 */
	public synchronized S remove(long sectionY) {
		Slot<S> slot = slots.remove(extent.requireSection(sectionY));
		if (slot == null) {
			return null;
		}
		presentCount--;
		if (slot.section != null) {
			loadedCount--;
		}
		forget(sectionY);
		return slot.section;
	}

	/** Number of sections that are stored or loaded. */
	public synchronized long presentCount() {
		return presentCount;
	}

	/** Number of sections that are loaded. */
	public synchronized long loadedCount() {
		return loadedCount;
	}

	/** Lowest present (stored or loaded) section Y, or {@link #NONE}. */
	public synchronized long lowestPresent() {
		return slots.isEmpty() ? NONE : slots.firstKey();
	}

	/** Highest present (stored or loaded) section Y, or {@link #NONE}. */
	public synchronized long highestPresent() {
		return slots.isEmpty() ? NONE : slots.lastKey();
	}

	/**
	 * Lowest present section strictly above {@code sectionY}, or {@link #NONE}.
	 * {@code sectionY} may lie outside the extent.
	 */
	public synchronized long nextPresentAbove(long sectionY) {
		Long key = slots.higherKey(sectionY);
		return key == null ? NONE : key;
	}

	/**
	 * Highest present section strictly below {@code sectionY}, or {@link #NONE}.
	 * {@code sectionY} may lie outside the extent.
	 */
	public synchronized long nextPresentBelow(long sectionY) {
		Long key = slots.lowerKey(sectionY);
		return key == null ? NONE : key;
	}

	/**
	 * The present section Ys from {@code fromSectionY} to {@code toSectionY},
	 * both inclusive, in ascending order: a copy, so the column may change
	 * while the caller works through it. Empty if {@code fromSectionY} is above
	 * {@code toSectionY}. Either bound may lie outside the extent.
	 */
	public synchronized long[] presentIn(long fromSectionY, long toSectionY) {
		if (fromSectionY > toSectionY) {
			return new long[0];
		}
		NavigableMap<Long, Slot<S>> range = slots.subMap(fromSectionY, true, toSectionY, true);
		long[] out = new long[range.size()];
		int i = 0;
		for (Map.Entry<Long, Slot<S>> entry : range.entrySet()) {
			out[i++] = entry.getKey();
		}
		return out;
	}

	@Override
	public synchronized String toString() {
		return "SectionColumn[" + extent + ", " + presentCount + " present, " + loadedCount + " loaded]";
	}
}
