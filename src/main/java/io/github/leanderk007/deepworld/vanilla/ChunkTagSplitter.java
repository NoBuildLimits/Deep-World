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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;

import io.github.leanderk007.deepworld.core.storage.BlockStateKey;
import io.github.leanderk007.deepworld.core.storage.CubePayloadCodec;
import io.github.leanderk007.deepworld.core.storage.DeepWorldStorageError;
import io.github.leanderk007.deepworld.core.storage.SectionPayloadCodec;

/**
 * Splits vanilla's chunk tag into storage format 7's parts and puts them back
 * together: one payload per 16×16×16 section (cube) holding everything about
 * it, stored on its own, and the X/Z's own part, which goes to its 2D data.
 *
 * <ul>
 *   <li><b>Cube</b> ({@link CubePayloadCodec}): the cube's block states as a
 *       {@link SectionPayloadCodec} payload (palette entries as
 *       {@link BlockStateKey} strings), its surface contributions (the
 *       entry's {@value #SECTION_SURFACE}, written by
 *       {@code SerializableChunkData}) as the payload's surface part, and as
 *       gzip NBT the rest of its {@code sections} entry (biomes,
 *       {@code BlockLight}, {@code SkyLight}, anything else the entry holds)
 *       under {@value #CUBE_SECTION}, the
 *       {@code block_entities}, {@code block_ticks} and {@code fluid_ticks}
 *       elements whose {@code y} lies in it, and its {@code PostProcessing}
 *       list. A cube gets a payload when any of that exists, all-air cubes
 *       included (their entry holds biomes and light). It also holds the
 *       {@code DataVersion} of the game that wrote it, as a cube left as stored
 *       can be older than its X/Z's tag; DeepWorld 1.0 wrote none, for 26.3
 *       ({@link ChunkStorageBridge#OLDEST_STORED_DATA_VERSION}).
 *   <li><b>X/Z</b>: every other entry of the tag as it is (status,
 *       structure starts and references, heightmaps, inhabited time, data
 *       version, …); the five lists above stay, emptied ({@code PostProcessing}
 *       keeps one empty list per section, its length), so splicing knows which
 *       the tag had. No list of cubes: which cubes exist is the storage's
 *       answer (the region file headers).
 * </ul>
 *
 * <p>{@link #splice} rebuilds the five lists from the payloads of the cubes the
 * storage has at the X/Z, in cube order. Elements of {@code block_entities} and the tick
 * lists come back grouped by cube, ascending, in their original order within
 * a cube; vanilla reads none of those lists in an order that means anything
 * across positions (vanilla's own tick list is saved in heap order).
 *
 * <p>All work is at NBT level, never {@code BlockState}, so no registry is
 * needed and vanilla's own parser still validates the spliced result. A
 * palette entry is, as 26.3's {@code BlockState.CODEC} writes it, either the
 * bare block name (the block's default state) or {@code {id, properties}} with
 * every property; a key without properties is spliced back as the bare name,
 * which means the same state. Vanilla's packed form, verified against 26.3
 * ({@code Strategy$1}, {@code SimpleBitStorage}): no {@code data} for a
 * one-entry palette, otherwise {@code max(4, ceil(log2(size)))} bits per cell,
 * cells never spanning two longs, cell order {@code (y*16+z)*16+x}.
 *
 * <p>SAVE: storage format 7. Stateless and thread-safe. Lives outside
 * {@code core} because it uses vanilla's NBT classes.
 */
public final class ChunkTagSplitter {

	private static final String SECTIONS = "sections";
	private static final String SECTION_Y = "Y";
	private static final String BLOCK_STATES = "block_states";
	private static final String BLOCK_ENTITIES = "block_entities";
	private static final String BLOCK_TICKS = "block_ticks";
	private static final String FLUID_TICKS = "fluid_ticks";
	private static final String POST_PROCESSING = "PostProcessing";
	private static final String Y_POS = "yPos";
	private static final String POSITION_Y = "y";
	private static final String PALETTE = "palette";
	private static final String DATA = "data";
	private static final String NAME = "id";
	private static final String PROPERTIES = "properties";
	private static final String STATUS = SerializableChunkData.STATUS_TAG;
	private static final String DATA_VERSION = "DataVersion";
	/** A {@code sections} entry's surface contributions, which go to the cube payload's surface part (everything-cubic step 15). */
	static final String SECTION_SURFACE = net.minecraft.world.level.chunk.storage.SerializableChunkData.SECTION_SURFACE_TAG;
	static final String FULL_STATUS = "minecraft:full";

	/** The lists whose elements go to the cube of their {@code y}, in the order {@link #splice} rebuilds them. */
	private static final String BLOCK_LIGHT = SerializableChunkData.BLOCK_LIGHT_TAG;
	private static final String SKY_LIGHT = SerializableChunkData.SKY_LIGHT_TAG;
	private static final List<String> POSITIONED_LISTS = List.of(BLOCK_ENTITIES, BLOCK_TICKS, FLUID_TICKS);
	/** The lists of a chunk tag that {@link #splice} rebuilds from the cubes. */
	static final List<String> CUBE_LISTS = List.of(SECTIONS, BLOCK_ENTITIES, BLOCK_TICKS, FLUID_TICKS, POST_PROCESSING);

	/**
	 * Key, inside a cube's NBT part, of its {@code sections} entry without {@code Y} and
	 * {@code block_states}. SAVE: part of storage format 7.
	 */
	public static final String CUBE_SECTION = "section";

	/** The keys a cube's NBT part may have. */
	private static final Set<String> CUBE_KEYS = Set.of(CUBE_SECTION, BLOCK_ENTITIES, BLOCK_TICKS, FLUID_TICKS, POST_PROCESSING, DATA_VERSION);
	/** For {@link #splice}: every cube is spliced in the form it was stored in, whichever game stored it. */
	private static final int AS_STORED = Integer.MIN_VALUE;

	/**
	 * Key, in a chunk tag handed to {@link #split} only, of the long array of cube Ys that are stored
	 * and left as stored: not in memory (Goal 3 step 8d) or unchanged since the last save (Step 1.3).
	 * Their payloads stay as stored ({@link Split#kept}). The tag must hold nothing for them;
	 * {@link #split} refuses it otherwise, rather than write a part of a cube over the whole. Never
	 * stored itself.
	 */
	public static final String UNLOADED_SECTIONS = "deepworld:unloaded_sections";
	private static final int CELLS = SectionPayloadCodec.CELLS;

	private ChunkTagSplitter() {
	}

	/** Whether {@code chunkTag} is that of a full chunk (vanilla's status {@value #FULL_STATUS}). */
	public static boolean isFull(CompoundTag chunkTag) {
		return FULL_STATUS.equals(chunkTag.getStringOr(STATUS, ""));
	}

	/**
	 * A chunk split up: the X/Z's own tag, the cube payloads by section Y (ascending), and the Ys of
	 * the cubes left as stored ({@value #UNLOADED_SECTIONS}), ascending.
	 */
	public record Split(CompoundTag column, Map<Long, byte[]> sections, long[] kept) {
	}

	/** Supplies the payload of a cube by its Y, or {@code null} if none is stored. */
	@FunctionalInterface
	public interface SectionSource {
		byte[] get(long sectionY) throws IOException;
	}

	/** What is gathered for one cube while splitting. */
	private static final class Cube {
		byte[] blocks;
		byte[] surface;
		final CompoundTag rest = new CompoundTag();
	}

	/**
	 * Splits a chunk tag. The input is not modified; the column tag and the
	 * cube parts share untouched child tags with it, so the input must not be
	 * changed afterwards.
	 *
	 * @throws IllegalArgumentException if the tag is not in the form described
	 *         in the class comment (nothing is guessed)
	 */
	public static Split split(CompoundTag chunkTag) {
		CompoundTag column = new CompoundTag();
		for (Map.Entry<String, Tag> entry : chunkTag.entrySet()) {
			String key = entry.getKey();
			if (!SECTIONS.equals(key) && !POSITIONED_LISTS.contains(key) && !POST_PROCESSING.equals(key) && !UNLOADED_SECTIONS.equals(key)) {
				column.put(key, entry.getValue());
			}
		}
		long[] unloaded = chunkTag.getLongArray(UNLOADED_SECTIONS).orElse(new long[0]);
		TreeMap<Long, Cube> cubes = new TreeMap<>();

		Tag sectionsTag = chunkTag.get(SECTIONS);
		if (sectionsTag != null) {
			for (Tag element : list(sectionsTag, SECTIONS)) {
				if (!(element instanceof CompoundTag section)) {
					throw new IllegalArgumentException("A 'sections' entry is not a compound");
				}
				// A byte as in vanilla where the section Y fits one, a long beyond (Goal 5).
				if (!(section.get(SECTION_Y) instanceof net.minecraft.nbt.NumericTag sectionY) || !(sectionY instanceof ByteTag || sectionY instanceof net.minecraft.nbt.LongTag)) {
					throw new IllegalArgumentException("A 'sections' entry has no byte or long 'Y'");
				}
				long y = sectionY.longValue();
				Cube cube = cubes.computeIfAbsent(y, k -> new Cube());
				if (cube.rest.contains(CUBE_SECTION)) {
					throw new IllegalArgumentException("Section Y " + y + " appears twice");
				}
				CompoundTag rest = new CompoundTag();
				for (Map.Entry<String, Tag> entry : section.entrySet()) {
					if (!SECTION_Y.equals(entry.getKey()) && !BLOCK_STATES.equals(entry.getKey()) && !SECTION_SURFACE.equals(entry.getKey())) {
						rest.put(entry.getKey(), entry.getValue());
					}
				}
				if (section.contains(SECTION_SURFACE)) {
					if (!(section.get(SECTION_SURFACE) instanceof net.minecraft.nbt.ByteArrayTag surface)) {
						throw new IllegalArgumentException("'" + SECTION_SURFACE + "' of section " + y + " is not a byte array");
					}
					cube.surface = surface.getAsByteArray();
				}
				cube.rest.put(CUBE_SECTION, rest);
				if (section.contains(BLOCK_STATES)) {
					CompoundTag blockStates = section.getCompound(BLOCK_STATES)
							.orElseThrow(() -> new IllegalArgumentException("'block_states' of section " + y + " is not a compound"));
					SectionPayloadCodec.Cells cells = decodeVanilla(blockStates, y);
					cube.blocks = SectionPayloadCodec.encode(cells.palette(), cells.cells());
				}
			}
			column.put(SECTIONS, new ListTag());
		}

		for (String key : POSITIONED_LISTS) {
			Tag listTag = chunkTag.get(key);
			if (listTag == null) {
				continue;
			}
			for (Tag element : list(listTag, key)) {
				if (!(element instanceof CompoundTag compound)) {
					throw new IllegalArgumentException("An element of '" + key + "' is not a compound");
				}
				// Vanilla reads a missing or non-numeric y as 0 (BlockEntity.getPosFromTag).
				long cubeY = compound.getLongOr(POSITION_Y, 0L) >> 4;
				Cube cube = cubes.computeIfAbsent(cubeY, k -> new Cube());
				if (!cube.rest.contains(key)) {
					cube.rest.put(key, new ListTag());
				}
				cube.rest.getListOrEmpty(key).add(element);
			}
			column.put(key, new ListTag());
		}

		Tag postProcessingTag = chunkTag.get(POST_PROCESSING);
		if (postProcessingTag != null) {
			ListTag lists = list(postProcessingTag, POST_PROCESSING);
			ListTag skeleton = new ListTag();
			for (int index = 0; index < lists.size(); index++) {
				if (!(lists.get(index) instanceof ListTag offsets)) {
					throw new IllegalArgumentException("Entry " + index + " of 'PostProcessing' is not a list");
				}
				skeleton.add(new ListTag());
				if (!offsets.isEmpty()) {
					int minSectionY = chunkTag.getInt(Y_POS)
							.orElseThrow(() -> new IllegalArgumentException("'PostProcessing' without a 'yPos'"));
					cubes.computeIfAbsent((long) minSectionY + index, k -> new Cube()).rest.put(POST_PROCESSING, offsets);
				}
			}
			column.put(POST_PROCESSING, skeleton);
		}

		for (long y : unloaded) {
			if (cubes.containsKey(y)) {
				throw new IllegalArgumentException("Cube " + y + " is stored but not in memory, and the chunk tag holds data for it;"
						+ " writing that would replace the stored cube with a part of it");
			}
		}

		// A cube of a full chunk is generated (Q3).
		boolean generated = isFull(chunkTag);
		Tag dataVersion = chunkTag.get(DATA_VERSION);
		Map<Long, byte[]> payloads = new LinkedHashMap<>();
		for (Map.Entry<Long, Cube> entry : cubes.entrySet()) {
			Cube cube = entry.getValue();
			if (dataVersion != null) {
				cube.rest.put(DATA_VERSION, dataVersion);
			}
			byte[] rest = cube.rest.isEmpty() ? null : compressed(cube.rest);
			payloads.put(entry.getKey(), CubePayloadCodec.encode(new CubePayloadCodec.Parts(cube.blocks, rest, cube.surface, generated)));
		}
		long[] kept = java.util.Arrays.stream(unloaded).sorted().distinct().toArray();
		return new Split(column, payloads, kept);
	}

	private static ListTag list(Tag tag, String key) {
		if (!(tag instanceof ListTag list)) {
			throw new IllegalArgumentException("'" + key + "' is not a list");
		}
		return list;
	}

	private static byte[] compressed(CompoundTag tag) {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream(1024);
		try {
			NbtIo.writeCompressed(tag, bytes);
		} catch (IOException e) {
			throw new IllegalStateException("In-memory NBT write failed", e);
		}
		return bytes.toByteArray();
	}

	/**
	 * Rebuilds, in {@code columnTag} (the X/Z's own tag, which is modified and returned), the
	 * sections and the four other lists from the payloads of the cubes {@code stored}.
	 *
	 * @param stored the Ys of the cubes stored at the X/Z, ascending
	 * @throws DeepWorldStorageError if a stored cube has no payload, one that cannot be decoded, or
	 *         one that does not fit the X/Z's tag
	 */
	public static CompoundTag splice(CompoundTag columnTag, long[] stored, SectionSource payloads) {
		return splice(columnTag, stored, payloads, null);
	}

	/**
	 * As {@link #splice(CompoundTag, long[], SectionSource)}, but only the cubes {@code inMemory} accepts are spliced
	 * (everything-cubic step 16, taking over from step 11b): the others stay in storage, listed in the tag's
	 * {@link SerializableChunkData#STORED_ONLY_CUBES_TAG} for the chunk's shape. Of each run of them stored one above the
	 * other, the lowest brings its light, without its blocks (the next one up if it has no sky light), unless a cube
	 * spliced with sky light lies right below it: what lies below the run and holds no light of its own takes its sky
	 * light from that layer, as it did when every cube was read.
	 * {@code null} splices every cube.
	 */
	public static CompoundTag splice(CompoundTag columnTag, long[] stored, SectionSource payloads,
			java.util.function.@org.jspecify.annotations.Nullable LongPredicate inMemory) {
		return splice(columnTag, stored, payloads, inMemory, AS_STORED);
	}

	/**
	 * As {@link #splice(CompoundTag, long[], SectionSource, java.util.function.LongPredicate)}, for the running game's data
	 * version {@code currentDataVersion}: a cube an older game stored is not spliced but listed on its own
	 * ({@link StoredUpgrade#OLDER_CUBES}), to be upgraded; one a newer game stored fails.
	 */
	static CompoundTag splice(CompoundTag columnTag, long[] stored, SectionSource payloads,
			java.util.function.@org.jspecify.annotations.Nullable LongPredicate inMemory, int currentDataVersion) {
		ListTag older = new ListTag();
		ListTag sections = new ListTag();
		it.unimi.dsi.fastutil.longs.LongArrayList storedOnly = new it.unimi.dsi.fastutil.longs.LongArrayList();
		// The last section entry with sky light, and whether the current run of stored-only cubes still needs its shade.
		long skyLightAt = Long.MIN_VALUE;
		boolean shadeNeeded = false;
		Map<String, ListTag> lists = new HashMap<>();
		POSITIONED_LISTS.forEach(key -> lists.put(key, new ListTag()));
		ListTag postProcessing = columnTag.getList(POST_PROCESSING).orElse(null);
		long previous = Long.MIN_VALUE;
		for (int i = 0; i < stored.length; i++) {
			long y = stored[i];
			if (i > 0 && y <= previous) {
				throw new DeepWorldStorageError("Cube Y " + y + " comes out of order");
			}
			previous = y;
			boolean lightOnly = false;
			if (inMemory != null && !inMemory.test(y)) {
				boolean inRun = !storedOnly.isEmpty() && storedOnly.getLong(storedOnly.size() - 1) == y - 1;
				storedOnly.add(y);
				// The lowest of a run (the next one up if that has no sky light), unless a spliced cube with sky light lies
				// right below it.
				shadeNeeded = inRun ? shadeNeeded : skyLightAt != y - 1;
				if (!shadeNeeded) {
					continue;
				}
				lightOnly = true;
			}
			CompoundTag rest;
			byte[] payload;
			byte[] blocks;
			byte[] surface;
			try {
				payload = payloads.get(y);
				if (payload == null) {
					throw new DeepWorldStorageError("Cube Y " + y + " exists but has no stored data; refusing to load the chunk"
							+ " rather than regenerate the cube");
				}
				CubePayloadCodec.Parts parts = CubePayloadCodec.decode(payload);
				blocks = parts.blocks();
				surface = parts.surface();
				rest = parts.rest() == null ? new CompoundTag()
						: NbtIo.readCompressed(new ByteArrayInputStream(parts.rest()), NbtAccounter.unlimitedHeap());
			} catch (IOException | RuntimeException e) { // a DeepWorldStorageError is an Error: it passes through
				throw new DeepWorldStorageError("Could not read the stored data of cube Y " + y + ": " + e, e);
			}
			for (String key : rest.keySet()) {
				if (!CUBE_KEYS.contains(key)) {
					throw new DeepWorldStorageError("Cube Y " + y + " holds an unknown part '" + key + "'");
				}
			}
			Tag sectionRest = rest.get(CUBE_SECTION);
			if (lightOnly) {
				if (sectionRest instanceof CompoundTag sectionTag) {
					CompoundTag entry = new CompoundTag();
					putSectionY(entry, y);
					for (String layer : List.of(BLOCK_LIGHT, SKY_LIGHT)) {
						Tag light = sectionTag.get(layer);
						if (light != null) {
							entry.put(layer, light);
						}
					}
					if (entry.contains(SKY_LIGHT)) {
						sections.add(entry);
						shadeNeeded = false;
					}
				}
				continue;
			}
			if (currentDataVersion != AS_STORED) {
				int version = versionOf(rest);
				if (version > currentDataVersion) {
					throw new DeepWorldStorageError("Cube Y " + y + " was stored by a newer version of the game (data version " + version
							+ ") than this one (" + currentDataVersion + "); the chunk is not loaded");
				}
				if (version < currentDataVersion) {
					older.add(spliceCube(y, payload));
					if (sectionRest instanceof CompoundTag sectionTag && sectionTag.contains(SKY_LIGHT)) {
						skyLightAt = y;
					}
					continue;
				}
			}
			if (surface != null && sectionRest == null) {
				throw new DeepWorldStorageError("Cube Y " + y + " has surface contributions but no section entry");
			}
			if (sectionRest != null || blocks != null) {
				if (!(sectionRest instanceof CompoundTag sectionTag)) {
					throw new DeepWorldStorageError("Cube Y " + y + " has block states but no section entry");
				}
				CompoundTag entry = new CompoundTag();
				putSectionY(entry, y);
				if (blocks != null) {
					SectionPayloadCodec.Cells cells;
					try {
						cells = SectionPayloadCodec.decodeCells(blocks);
					} catch (IOException | RuntimeException e) {
						throw new DeepWorldStorageError("Could not read the block states of cube Y " + y + ": " + e, e);
					}
					entry.put(BLOCK_STATES, encodeVanilla(cells, y));
				}
				for (Map.Entry<String, Tag> field : sectionTag.entrySet()) {
					entry.put(field.getKey(), field.getValue());
				}
				if (entry.contains(SKY_LIGHT)) {
					skyLightAt = y;
				}
				if (surface != null) {
					entry.putByteArray(SECTION_SURFACE, surface);
				}
				sections.add(entry);
			}
			for (String key : POSITIONED_LISTS) {
				Tag part = rest.get(key);
				if (part != null) {
					if (!(part instanceof ListTag elements)) {
						throw new DeepWorldStorageError("'" + key + "' of cube Y " + y + " is not a list");
					}
					lists.get(key).addAll(elements);
				}
			}
			Tag offsets = rest.get(POST_PROCESSING);
			if (offsets != null) {
				int minSectionY = columnTag.getInt(Y_POS).orElseThrow(
						() -> new DeepWorldStorageError("Cube Y " + y + " has post-processing but the column has no 'yPos'"));
				long index = y - minSectionY;
				if (postProcessing == null || index < 0 || index >= postProcessing.size()) {
					throw new DeepWorldStorageError("Cube Y " + y + " has post-processing outside the column's list");
				}
				postProcessing.set((int) index, offsets);
			}
		}
		putBack(columnTag, SECTIONS, sections);
		for (String key : POSITIONED_LISTS) {
			putBack(columnTag, key, lists.get(key));
		}
		if (!storedOnly.isEmpty()) {
			columnTag.putLongArray(SerializableChunkData.STORED_ONLY_CUBES_TAG, storedOnly.toLongArray());
		}
		if (!older.isEmpty()) {
			columnTag.put(StoredUpgrade.OLDER_CUBES, older);
		}
		return columnTag;
	}

	/** The data version of the game that stored a cube with NBT part {@code rest}. */
	private static int versionOf(CompoundTag rest) {
		return rest.getIntOr(DATA_VERSION, ChunkStorageBridge.OLDEST_STORED_DATA_VERSION);
	}

	/** A section entry's Y: a byte as in vanilla where it fits one, a long beyond (Goal 5). */
	private static void putSectionY(CompoundTag entry, long y) {
		if (y >= Byte.MIN_VALUE && y <= Byte.MAX_VALUE) {
			entry.putByte(SECTION_Y, (byte) y);
		} else {
			entry.putLong(SECTION_Y, y);
		}
	}

	/**
	 * One stored cube on its own, in a chunk tag's form: {@code sections} (its entry, if it has one),
	 * {@code block_entities}, {@code block_ticks}, {@code fluid_ticks} and {@code PostProcessing}
	 * (with {@code yPos} the cube's Y, so its list is the only one), with the {@code DataVersion} it was stored with
	 * ({@link StoredUpgrade#cube} upgrades it).
	 *
	 * @throws DeepWorldStorageError if the payload cannot be decoded
	 */
	public static CompoundTag spliceCube(long sectionY, byte[] payload) {
		CompoundTag column = new CompoundTag();
		for (String key : List.of(SECTIONS, BLOCK_ENTITIES, BLOCK_TICKS, FLUID_TICKS)) {
			column.put(key, new ListTag());
		}
		ListTag postProcessing = new ListTag();
		postProcessing.add(new ListTag());
		column.put(POST_PROCESSING, postProcessing);
		// yPos is an int in vanilla's tag; a cube beyond that range has no post-processing to place.
		if (sectionY == (int) sectionY) {
			column.putInt(Y_POS, (int) sectionY);
		}
		splice(column, new long[] {sectionY}, y -> y == sectionY ? payload : null);
		try {
			byte[] rest = CubePayloadCodec.decode(payload).rest();
			column.putInt(DATA_VERSION, versionOf(rest == null ? new CompoundTag()
					: NbtIo.readCompressed(new ByteArrayInputStream(rest), NbtAccounter.unlimitedHeap())));
		} catch (IOException e) {
			throw new DeepWorldStorageError("Could not read the stored data of cube Y " + sectionY + ": " + e, e);
		}
		return column;
	}

	/** Puts a rebuilt list where the column kept its emptied one; a list the column did not have must be empty. */
	private static void putBack(CompoundTag columnTag, String key, ListTag rebuilt) {
		if (columnTag.contains(key)) {
			columnTag.put(key, rebuilt);
		} else if (!rebuilt.isEmpty()) {
			throw new DeepWorldStorageError("The stored cubes hold '" + key + "' but the stored column has no such list");
		}
	}

	/** Vanilla's bits per cell for a palette of {@code size} entries; 0 means no {@code data}. */
	static int vanillaBits(int size) {
		return size <= 1 ? 0 : Math.max(4, 32 - Integer.numberOfLeadingZeros(size - 1));
	}

	/** Vanilla {@code block_states} to state keys: the palette and one palette index per cell. */
	private static SectionPayloadCodec.Cells decodeVanilla(CompoundTag blockStates, long y) {
		for (String key : blockStates.keySet()) {
			if (!PALETTE.equals(key) && !DATA.equals(key)) {
				throw new IllegalArgumentException("Unknown key '" + key + "' in block_states of section " + y);
			}
		}
		ListTag paletteTag = blockStates.getList(PALETTE)
				.orElseThrow(() -> new IllegalArgumentException("No palette in section " + y));
		int size = paletteTag.size();
		if (size < 1) {
			throw new IllegalArgumentException("Empty palette in section " + y);
		}
		String[] palette = new String[size];
		for (int i = 0; i < size; i++) {
			Tag entry = paletteTag.get(i);
			if (entry instanceof StringTag(String blockName)) {
				// 26.3 writes a block's default state as its bare name.
				palette[i] = BlockStateKey.format(blockName, java.util.Collections.emptySortedMap());
			} else if (entry instanceof CompoundTag compound) {
				palette[i] = stateKey(compound, y);
			} else {
				throw new IllegalArgumentException("Palette entry " + i + " of section " + y
						+ " is neither a block name nor a compound");
			}
		}
		int[] cells = new int[CELLS];
		int bits = vanillaBits(size);
		if (bits == 0) {
			return new SectionPayloadCodec.Cells(palette, cells); // every cell is entry 0
		}
		long[] data = blockStates.getLongArray(DATA)
				.orElseThrow(() -> new IllegalArgumentException("No data for the " + size + "-entry palette of section " + y));
		int perLong = 64 / bits;
		int expectedLongs = (CELLS + perLong - 1) / perLong;
		if (data.length != expectedLongs) {
			throw new IllegalArgumentException("Section " + y + " has " + data.length + " data longs, expected "
					+ expectedLongs + " for a " + size + "-entry palette");
		}
		long mask = (1L << bits) - 1;
		int cell = 0;
		for (long word : data) { // word by word, without a division per cell
			for (int k = 0; k < perLong && cell < CELLS; k++) {
				int index = (int) (word & mask);
				word >>>= bits;
				if (index >= size) {
					throw new IllegalArgumentException("Palette index " + index + " out of range in section " + y);
				}
				cells[cell++] = index;
			}
		}
		return new SectionPayloadCodec.Cells(palette, cells);
	}

	private static String stateKey(CompoundTag entry, long y) {
		TreeMap<String, String> properties = new TreeMap<>();
		String name = null;
		for (Map.Entry<String, Tag> field : entry.entrySet()) {
			if (NAME.equals(field.getKey())) {
				name = field.getValue().asString()
						.orElseThrow(() -> new IllegalArgumentException("Block name is not a string in section " + y));
			} else if (PROPERTIES.equals(field.getKey())) {
				if (!(field.getValue() instanceof CompoundTag propertiesTag)) {
					throw new IllegalArgumentException("Properties are not a compound in section " + y);
				}
				for (Map.Entry<String, Tag> property : propertiesTag.entrySet()) {
					properties.put(property.getKey(), property.getValue().asString().orElseThrow(
							() -> new IllegalArgumentException("Property value is not a string in section " + y)));
				}
			} else {
				// Storing only the id and the properties would silently drop this field.
				throw new IllegalArgumentException("Unknown key '" + field.getKey() + "' in a palette entry of section " + y);
			}
		}
		if (name == null) {
			throw new IllegalArgumentException("Palette entry without an id in section " + y);
		}
		return BlockStateKey.format(name, properties);
	}

	/** Stored cells to vanilla {@code block_states}, palette in order of first appearance as vanilla writes it. */
	private static CompoundTag encodeVanilla(SectionPayloadCodec.Cells stored, long y) {
		String[] storedPalette = stored.palette();
		// Equal strings are one state; entries no cell uses are left out. A payload DeepWorld wrote has
		// neither, but nothing here relies on that.
		Map<String, Integer> firstIndex = new HashMap<>();
		int[] canonical = new int[storedPalette.length];
		for (int i = 0; i < storedPalette.length; i++) {
			Integer first = firstIndex.putIfAbsent(storedPalette[i], i);
			canonical[i] = first == null ? i : first;
		}
		int[] newId = new int[storedPalette.length];
		java.util.Arrays.fill(newId, -1);
		List<String> palette = new ArrayList<>();
		int[] indices = new int[CELLS];
		for (int cell = 0; cell < CELLS; cell++) {
			int state = canonical[stored.cells()[cell]];
			int id = newId[state];
			if (id < 0) {
				id = palette.size();
				newId[state] = id;
				palette.add(storedPalette[state]);
			}
			indices[cell] = id;
		}
		ListTag paletteTag = new ListTag();
		for (String key : palette) {
			BlockStateKey.Parsed parsed;
			try {
				parsed = BlockStateKey.parse(key);
			} catch (IllegalArgumentException e) {
				throw new DeepWorldStorageError("Malformed block state '" + key + "' stored for cube Y " + y, e);
			}
			if (parsed.properties().isEmpty()) {
				paletteTag.add(StringTag.valueOf(parsed.name()));
				continue;
			}
			CompoundTag entry = new CompoundTag();
			entry.putString(NAME, parsed.name());
			CompoundTag properties = new CompoundTag();
			parsed.properties().forEach(properties::putString);
			entry.put(PROPERTIES, properties);
			paletteTag.add(entry);
		}
		CompoundTag blockStates = new CompoundTag();
		blockStates.put(PALETTE, paletteTag);
		int bits = vanillaBits(palette.size());
		if (bits > 0) {
			int perLong = 64 / bits;
			long[] data = new long[(CELLS + perLong - 1) / perLong];
			int cell = 0;
			for (int w = 0; w < data.length; w++) { // word by word, without a division per cell
				long word = 0;
				for (int k = 0; k < perLong && cell < CELLS; k++) {
					word |= (long) indices[cell++] << (k * bits);
				}
				data[w] = word;
			}
			blockStates.putLongArray(DATA, data);
		}
		return blockStates;
	}
}
