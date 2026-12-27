/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.vanilla;

import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;

import io.github.leanderk007.deepworld.core.coord.DeepPos;
import io.github.leanderk007.deepworld.core.storage.DeepWorldStorageError;
import io.github.leanderk007.deepworld.core.storage.RegionKey;

/**
 * Splits vanilla's per-column entity and point-of-interest tags into one part per 16×16×16
 * section, with no column part, and puts them back together (storage format 7, Q3). This is what
 * lets DeepWorld store entities and POI three-dimensionally addressed, like cubes.
 *
 * <p>Each section part is a vanilla tag of its own: every entry of the column's tag except the
 * one that is split ({@code DataVersion}, {@code Position}, …), plus that section's share of the
 * split entry. Splicing takes those entries from the parts, which must all agree, and joins the
 * shares. A tag with nothing to split has no part at all: "no data".
 *
 * <p>Everything-cubic step 18: the game reads and writes each part on its own, as the complete tag it
 * is ({@link CubeStorageBridge#readCube}), and upgrades it on its own, so parts stored by different game
 * versions in one X/Z never need to agree. Splitting and splicing whole tags remain for whole vanilla
 * tags (the import, step 25).
 *
 * <h2>Entities</h2>
 * Vanilla's tag is {@code {DataVersion, Position, Entities: [...]}}. Every entity goes to the
 * section its {@code Pos} lies in (Y floor-divided by 16); an entity without a readable position
 * goes to section 0, and a position outside DeepWorld's addressable height is clamped to its edge
 * section. An element of the list that is not a compound is refused: there is no column part
 * left to keep it in, and nothing is dropped silently.
 *
 * <h2>Points of interest</h2>
 * Vanilla's tag is {@code {DataVersion, Sections: {"<y>": {...}}}}: already per section. Each
 * entry becomes the section part of its Y; an entry whose key is not a plain section number, or
 * that is not a compound, is refused.
 *
 * <p>All work is at NBT level. Stateless and thread-safe. Lives outside {@code core} because it
 * uses vanilla's NBT classes. SAVE: storage format 7.
 */
public final class CubeTagSplitter {

	private static final String ENTITIES = "Entities";
	private static final String POSITION = "Pos";
	private static final String POI_SECTIONS = "Sections";

	/** Lowest and highest section Y DeepWorld can address. */
	static final long MIN_SECTION_Y = Math.floorDiv(DeepPos.MIN_VERTICAL, (long) RegionKey.SECTION_SIZE);
	static final long MAX_SECTION_Y = Math.floorDiv(DeepPos.MAX_VERTICAL, (long) RegionKey.SECTION_SIZE);

	private CubeTagSplitter() {
	}

	/** Supplies the part of a section by its Y, or {@code null} if none is stored. */
	@FunctionalInterface
	public interface SectionSource {
		CompoundTag get(long sectionY) throws IOException;
	}

	/** How one kind of tag is split and spliced. */
	public interface Kind {
		/**
		 * Splits a tag as vanilla wrote it into its section parts by section Y, ascending; none if the
		 * tag holds nothing to split. The input is not modified; the parts share child tags with it.
		 *
		 * @throws IllegalArgumentException if the tag is not in the form described in the class comment
		 */
		Map<Long, CompoundTag> split(CompoundTag tag);

		/**
		 * Rebuilds vanilla's tag from the parts of the sections {@code ys} (ascending); empty if there
		 * are none.
		 *
		 * @throws DeepWorldStorageError if a part is missing, unreadable, not in its form, or does not
		 *         agree with the others
		 */
		Optional<CompoundTag> splice(long[] ys, SectionSource sections);
	}

	/** Entity chunks ({@code entities/} in vanilla). */
	public static final Kind ENTITY_CHUNKS = new Kind() {
		@Override
		public Map<Long, CompoundTag> split(CompoundTag tag) {
			return splitEntities(tag);
		}

		@Override
		public Optional<CompoundTag> splice(long[] ys, SectionSource sections) {
			return spliceParts(ys, sections, ENTITIES, (y, share, joined) -> {
				if (!(share instanceof ListTag entities)) {
					throw new DeepWorldStorageError("The stored entities of section Y " + y + " hold no '" + ENTITIES + "' list");
				}
				ListTag all = joined == null ? new ListTag() : (ListTag) joined;
				all.addAll(entities);
				return all;
			});
		}
	};

	/** Point-of-interest chunks ({@code poi/} in vanilla). */
	public static final Kind POI_CHUNKS = new Kind() {
		@Override
		public Map<Long, CompoundTag> split(CompoundTag tag) {
			return splitPoi(tag);
		}

		@Override
		public Optional<CompoundTag> splice(long[] ys, SectionSource sections) {
			return spliceParts(ys, sections, POI_SECTIONS, (y, share, joined) -> {
				String key = Long.toString(y);
				if (!(share instanceof CompoundTag bySection) || bySection.size() != 1
						|| !(bySection.get(key) instanceof CompoundTag section)) {
					throw new DeepWorldStorageError("The stored points of interest of section Y " + y
							+ " are not that section's alone");
				}
				CompoundTag all = joined == null ? new CompoundTag() : (CompoundTag) joined;
				all.put(key, section);
				return all;
			});
		}
	};

	/** The section an entity standing at {@code y} is stored in. */
	static long sectionOf(double y) {
		if (Double.isNaN(y)) {
			return 0L;
		}
		double section = Math.floor(y / RegionKey.SECTION_SIZE);
		if (section <= MIN_SECTION_Y) {
			return MIN_SECTION_Y;
		}
		if (section >= MAX_SECTION_Y) {
			return MAX_SECTION_Y;
		}
		return (long) section;
	}

	/** A part holding every entry of {@code tag} except {@code split}, which the caller adds. */
	private static CompoundTag shared(CompoundTag tag, String split) {
		CompoundTag copy = new CompoundTag();
		for (Map.Entry<String, Tag> entry : tag.entrySet()) {
			if (!split.equals(entry.getKey())) {
				copy.put(entry.getKey(), entry.getValue());
			}
		}
		return copy;
	}

	private static Map<Long, CompoundTag> splitEntities(CompoundTag tag) {
		TreeMap<Long, CompoundTag> sections = new TreeMap<>();
		Tag entities = tag.get(ENTITIES);
		if (entities == null) {
			return sections;
		}
		if (!(entities instanceof ListTag list)) {
			throw new IllegalArgumentException("'" + ENTITIES + "' is not a list");
		}
		for (Tag element : list) {
			if (!(element instanceof CompoundTag entity)) {
				throw new IllegalArgumentException("An element of '" + ENTITIES + "' is not a compound");
			}
			Optional<ListTag> position = entity.getList(POSITION);
			long y = position.isPresent() && position.get().size() == 3
					? sectionOf(position.get().getDoubleOr(1, Double.NaN))
					: 0L;
			CompoundTag section = sections.computeIfAbsent(y, key -> {
				CompoundTag created = shared(tag, ENTITIES);
				created.put(ENTITIES, new ListTag());
				return created;
			});
			section.getListOrEmpty(ENTITIES).add(entity);
		}
		return sections;
	}

	private static Map<Long, CompoundTag> splitPoi(CompoundTag tag) {
		TreeMap<Long, CompoundTag> sections = new TreeMap<>();
		Tag stored = tag.get(POI_SECTIONS);
		if (stored == null) {
			return sections;
		}
		if (!(stored instanceof CompoundTag bySection)) {
			throw new IllegalArgumentException("'" + POI_SECTIONS + "' is not a compound");
		}
		for (Map.Entry<String, Tag> entry : bySection.entrySet()) {
			Long y = sectionNumber(entry.getKey());
			if (y == null || !(entry.getValue() instanceof CompoundTag section)) {
				throw new IllegalArgumentException("Entry '" + entry.getKey() + "' of '" + POI_SECTIONS
						+ "' is not a section's compound");
			}
			CompoundTag part = shared(tag, POI_SECTIONS);
			CompoundTag own = new CompoundTag();
			own.put(entry.getKey(), section);
			part.put(POI_SECTIONS, own);
			sections.put(y, part);
		}
		return sections;
	}

	/** Joins one section's share of the split entry to what is joined so far ({@code null} at first). */
	@FunctionalInterface
	private interface Joiner {
		Tag join(long y, Tag share, Tag joined);
	}

	private static Optional<CompoundTag> spliceParts(long[] ys, SectionSource sections, String split, Joiner joiner) {
		CompoundTag shared = null;
		Tag joined = null;
		for (long y : ys) {
			CompoundTag part = part(sections, y);
			CompoundTag own = shared(part, split);
			if (shared == null) {
				shared = own;
			} else if (!shared.equals(own)) {
				// One save writes every part of a column, so they agree; a part from another save is not spliced in.
				throw new DeepWorldStorageError("The stored part of section Y " + y + " does not agree with the other"
						+ " sections of its column (" + own + " against " + shared + "); refusing to load the column");
			}
			joined = joiner.join(y, part.get(split), joined);
		}
		if (shared == null) {
			return Optional.empty();
		}
		shared.put(split, joined);
		return Optional.of(shared);
	}

	/** {@code key} as a section Y if it is exactly the decimal form of one DeepWorld can address, else {@code null}. */
	private static Long sectionNumber(String key) {
		long value;
		try {
			value = Long.parseLong(key);
		} catch (NumberFormatException e) {
			return null;
		}
		if (value < MIN_SECTION_Y || value > MAX_SECTION_Y || !Long.toString(value).equals(key)) {
			return null; // "+5" or "05" would not come back as the same key
		}
		return value;
	}

	private static CompoundTag part(SectionSource sections, long y) {
		CompoundTag section;
		try {
			section = sections.get(y);
		} catch (IOException | RuntimeException e) {
			throw new DeepWorldStorageError("Could not read the stored part of section Y " + y + ": " + e, e);
		}
		if (section == null) {
			throw new DeepWorldStorageError("Section Y " + y + " exists but has no stored part; refusing to load the"
					+ " column rather than lose what was in it");
		}
		return section;
	}
}
