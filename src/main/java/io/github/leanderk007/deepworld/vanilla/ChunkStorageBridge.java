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
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.StreamTagVisitor;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;

import io.github.leanderk007.deepworld.core.storage.ColumnDataCodec;
import io.github.leanderk007.deepworld.core.storage.DeepWorldStorage;
import io.github.leanderk007.deepworld.core.storage.DeepWorldStorageError;
import io.github.leanderk007.deepworld.core.world.GenerationJobs;

/**
 * Moves vanilla chunk tags in and out of a {@link DeepWorldStorage}. Keeps the
 * {@code ChunkMap} mixin thin.
 *
 * <p>Stored form (storage format 7): each 16×16×16 section (cube) is one
 * payload on its own with everything stored about it; the X/Z's own tag from
 * {@link ChunkTagSplitter#split} goes, as {@link NbtIo#writeCompressed} output,
 * into the structures part of its 2D data ({@link ColumnDataCodec}), except its
 * surface index ({@value #SURFACE_INDEX}), which is the 2D data's surface part
 * (everything-cubic step 15, Q4) and is put back into the tag on reading. There is no
 * list of cubes: reading splices in every cube the storage has at the X/Z.
 * Only full chunks are stored here, with the job status {@code GENERATED}
 * (everything-cubic step 13); an X/Z whose 2D data holds only structure data
 * ({@link GenerationStore}) reads as never stored.
 *
 * <p>Reading splices the cubes back in before the tag is handed to vanilla,
 * so vanilla (its DataFixer included) only ever sees an ordinary vanilla chunk
 * tag, never DeepWorld's encoding.
 *
 * <h2>Other game versions</h2>
 * What is stored has the form of the game version that saved it: the X/Z's own
 * tag that of its {@code DataVersion}, each cube that of its own
 * ({@link ChunkTagSplitter}), as a save leaves the cubes that are not in memory
 * as they are. A read hands the X/Z's tag on as stored, with the cubes of an
 * <em>older</em> game listed apart, and {@link StoredUpgrade} (which runs right
 * after the read) upgrades each part with vanilla's own DataFixer. The chunk is
 * stored in the new version when it is next saved. Two cases still fail closed:
 * data saved by a <em>newer</em> game than the running one (names the running
 * game does not know would be lost), and a column older than
 * {@link #OLDEST_STORED_DATA_VERSION}, which DeepWorld cannot have written.
 *
 * <p>SAVE: a later port must keep splicing columns of an old data version in
 * the palette form that version wrote ({@link ChunkTagSplitter}), because that
 * is the form vanilla's DataFixer expects for it.
 *
 * <p>Every read, decode or splice failure reaches the caller as a
 * {@code DeepWorldStorageError} (through the storage, which also trips its
 * fail-closed latch), never as an {@code IOException}.
 *
 * <p>Stateless. The encode step runs on the storage's encode thread and the
 * decode step on its I/O thread; neither touches shared state.
 */
public final class ChunkStorageBridge {

	/**
	 * The data version of Minecraft 26.3, the first game version a DeepWorld release wrote. No
	 * DeepWorld column can be older. Never raise it: a stored column older than this would be refused.
	 */
	public static final int OLDEST_STORED_DATA_VERSION = 5023;

	private static final String DATA_VERSION = "DataVersion";
	/**
	 * Vanilla's per-column fields a generated X/Z does not keep in its 2D data (everything-cubic Q11): its status (always
	 * full), last update (read by nothing), whether its light is on (a job's chunk is lit, and stored light is trusted),
	 * and the data of upgrading an old vanilla world (blending, retrogen, upgrade data), which a job's chunk never has.
	 * InhabitedTime stays. SAVE: storage format 7.
	 */
	private static final java.util.List<String> NOT_KEPT = java.util.List.of(
			SerializableChunkData.STATUS_TAG, "LastUpdate", SerializableChunkData.IS_LIGHT_ON_TAG, "blending_data", "retrogen", "UpgradeData");
	private static final String X_POS = "xPos";
	/** The chunk tag's surface index ({@code SerializableChunkData}), stored as the surface part of the 2D data. */
	static final String SURFACE_INDEX = net.minecraft.world.level.chunk.storage.SerializableChunkData.SURFACE_INDEX_TAG;
	private static final String Z_POS = "zPos";

	private ChunkStorageBridge() {
	}

	/**
	 * Stores the chunk tag that {@code tagSupplier} returns. Never throws: every
	 * failure is in the returned future (vanilla's caller relies on that to keep
	 * its count of active writes right).
	 */
	public static CompletableFuture<Void> write(DeepWorldStorage storage, long chunkX, long chunkZ,
			Supplier<CompoundTag> tagSupplier) {
		return storage.write(chunkX, chunkZ, () -> encode(tagSupplier.get()));
	}

	/**
	 * Reads a chunk tag, complete with block states, or empty if the chunk was
	 * never stored. The tag keeps the {@code DataVersion} it was stored with; {@link StoredUpgrade#chunk} upgrades it.
	 *
	 * @param currentDataVersion the running game's data version; a column stored by a newer one fails closed
	 */
	public static CompletableFuture<Optional<CompoundTag>> read(DeepWorldStorage storage, long chunkX, long chunkZ,
			int currentDataVersion) {
		return read(storage, chunkX, chunkZ, currentDataVersion, null);
	}

	/**
	 * As {@link #read(DeepWorldStorage, long, long, int)}; with {@code generatedRange}, the cubes of that range missing
	 * from storage are noted in the tag for {@link CubeRepair} (everything-cubic step 13).
	 */
	public static CompletableFuture<Optional<CompoundTag>> read(DeepWorldStorage storage, long chunkX, long chunkZ,
			int currentDataVersion, io.github.leanderk007.deepworld.core.world.@org.jspecify.annotations.Nullable VerticalExtent generatedRange) {
		return read(storage, chunkX, chunkZ, currentDataVersion, generatedRange, null);
	}

	/**
	 * As {@link #read(DeepWorldStorage, long, long, int, VerticalExtent)}; with {@code inMemory}, only the stored cubes it
	 * accepts are read with the X/Z, the others listed as stored only ({@link ChunkTagSplitter#splice(CompoundTag, long[],
	 * ChunkTagSplitter.SectionSource, java.util.function.LongPredicate)}, everything-cubic step 16). It is asked on the I/O thread.
	 */
	public static CompletableFuture<Optional<CompoundTag>> read(DeepWorldStorage storage, long chunkX, long chunkZ,
			int currentDataVersion, io.github.leanderk007.deepworld.core.world.@org.jspecify.annotations.Nullable VerticalExtent generatedRange,
			java.util.function.@org.jspecify.annotations.Nullable LongPredicate inMemory) {
		// Never stored, or only its structure data (everything-cubic step 13): no chunk, its generation job makes it. Cubes
		// without a generated X/Z are what a crash left of a first save; that save is made again.
		return storage.read(chunkX, chunkZ, (columnData, cubes) -> {
			if (columnData == null || !generated(columnData)) {
				return Optional.empty();
			}
			long[] stored = cubes.ys();
			CompoundTag tag = decode(columnData, stored, cubes::read, chunkX, chunkZ, currentDataVersion, inMemory);
			if (generatedRange != null) {
				long[] missing = CubeRepair.missingCubes(generatedRange, stored);
				if (missing.length > 0) {
					tag.putLongArray(CubeRepair.MISSING_CUBES, missing);
				}
			}
			return Optional.of(tag);
		});
	}

	/**
	 * Feeds the stored column of a chunk (everything but its block states) to {@code visitor}, as
	 * vanilla's {@code ChunkScanAccess} does for a region file; nothing is visited if the chunk was
	 * never stored. This is what vanilla's structure checks ({@code /locate}, explorer maps, eyes
	 * of ender) read instead of loading the chunk. The column is read as stored, without
	 * upgrading: the caller checks the {@code DataVersion} itself. The visitor runs on the
	 * storage's I/O thread, and the read never waits for a pending write, so the caller may block
	 * on the returned future from any thread. A damaged stored column trips the storage's
	 * fail-closed latch and fails the returned future with a {@link DeepWorldStorageError}, as
	 * {@link #read} does.
	 */
	public static CompletableFuture<Void> scan(DeepWorldStorage storage, long chunkX, long chunkZ, StreamTagVisitor visitor) {
		return storage.peekColumnData(chunkX, chunkZ).thenCompose(columnData -> {
			if (columnData.isEmpty()) {
				return CompletableFuture.completedFuture(null);
			}
			try {
				NbtIo.parseCompressed(new ByteArrayInputStream(vanillaPart(columnData.get())), visitor, NbtAccounter.unlimitedHeap());
				return CompletableFuture.completedFuture(null);
			} catch (IOException e) {
				DeepWorldStorageError error = new DeepWorldStorageError(
						"Could not scan the stored column of chunk " + chunkX + ", " + chunkZ, e);
				storage.fail(error);
				return CompletableFuture.failedFuture(error);
			}
		});
	}

	/** Chunk tag to payloads. Encode thread. */
	static DeepWorldStorage.CubeWrites encode(CompoundTag chunkTag) {
		ChunkTagSplitter.Split split = ChunkTagSplitter.split(chunkTag);
		boolean full = ChunkTagSplitter.isFull(chunkTag);
		if (full) {
			// Restored on reading (decode): a generated X/Z's chunk is full and lit.
			NOT_KEPT.forEach(split.column()::remove);
		}
		// everything-cubic step 15: the surface index is the 2D data's own part, not the chunk tag's.
		byte[] surfaceIndex = split.column().getByteArray(SURFACE_INDEX).orElse(null);
		split.column().remove(SURFACE_INDEX);
		ByteArrayOutputStream bytes = new ByteArrayOutputStream(8192);
		try {
			NbtIo.writeCompressed(split.column(), bytes);
		} catch (IOException e) {
			throw new IllegalStateException("In-memory NBT write failed", e);
		}
		// everything-cubic step 13: only a generated chunk is stored (ChunkMapMixin), with every cube its job installed and
		// the job status GENERATED, in this one write: the status is stored after its cubes (DeepWorldStorage's commit order).
		int jobStatus = full ? GenerationJobs.Status.GENERATED.code() : ColumnDataCodec.NO_JOB;
		byte[] columnData = ColumnDataCodec.encode(new ColumnDataCodec.ColumnData(jobStatus, surfaceIndex, bytes.toByteArray()));
		java.util.Set<Long> kept = new java.util.HashSet<>();
		for (long y : split.kept()) {
			kept.add(y);
		}
		return new DeepWorldStorage.CubeWrites(split.sections(), kept, columnData);
	}

	/** Whether the stored 2D data is that of a generated X/Z, whose chunk is stored. */
	static boolean generated(byte[] columnData) throws IOException {
		int status = ColumnDataCodec.decode(columnData).jobStatus();
		try {
			return GenerationJobs.Status.ofCode(status).reached(GenerationJobs.Status.GENERATED);
		} catch (IllegalArgumentException e) {
			throw new IOException("The stored 2D data has an unknown job status " + status, e);
		}
	}

	/** The X/Z's own tag, compressed, from its stored 2D data. */
	static byte[] vanillaPart(byte[] columnData) throws IOException {
		byte[] part = ColumnDataCodec.decode(columnData).structures();
		if (part == null) {
			throw new IOException("The stored 2D data holds no chunk tag");
		}
		return part;
	}

	/**
	 * Stored data to chunk tag: the 2D data and the cubes {@code cubeYs} (ascending). I/O thread. Any exception
	 * here is turned into a storage error by the caller.
	 */
	static CompoundTag decode(byte[] columnData, long[] cubeYs, ChunkTagSplitter.SectionSource sections, long chunkX,
			long chunkZ, int currentDataVersion) throws IOException {
		return decode(columnData, cubeYs, sections, chunkX, chunkZ, currentDataVersion, null);
	}

	/** As above; only the cubes {@code inMemory} accepts are spliced ({@code null}: all). I/O thread. */
	static CompoundTag decode(byte[] columnData, long[] cubeYs, ChunkTagSplitter.SectionSource sections, long chunkX,
			long chunkZ, int currentDataVersion, java.util.function.@org.jspecify.annotations.Nullable LongPredicate inMemory) throws IOException {
		CompoundTag tag = NbtIo.readCompressed(new ByteArrayInputStream(vanillaPart(columnData)), NbtAccounter.unlimitedHeap());
		if (tag.contains(SURFACE_INDEX)) {
			throw new IOException("The stored chunk tag of chunk " + chunkX + ", " + chunkZ + " holds a surface index of its own");
		}
		int stored = tag.getIntOr(DATA_VERSION, -1);
		if (stored > currentDataVersion) {
			throw new IOException("Chunk " + chunkX + ", " + chunkZ + " was stored with data version " + stored
					+ ", by a newer version of the game than this one (data version " + currentDataVersion
					+ "). A world cannot be opened with an older game than it was last saved with, so the chunk"
					+ " is not loaded");
		}
		if (stored < OLDEST_STORED_DATA_VERSION) {
			throw new IOException("Chunk " + chunkX + ", " + chunkZ + " claims data version " + stored
					+ ", which is older than any DeepWorld world can be (" + OLDEST_STORED_DATA_VERSION
					+ "); the stored column is damaged, so the chunk is not loaded");
		}
		// stored <= current: handed on as stored. StoredUpgrade#chunk, which follows the read, brings an older one up to date.
		// A chunk's position is an int where it fits and a long beyond (Goal 5); either is read as a long.
		Optional<Long> x = tag.getLong(X_POS);
		Optional<Long> z = tag.getLong(Z_POS);
		if (x.isEmpty() || z.isEmpty() || x.get() != chunkX || z.get() != chunkZ) {
			throw new IOException("Chunk " + chunkX + ", " + chunkZ + " holds the data of chunk "
					+ x.map(String::valueOf).orElse("?") + ", " + z.map(String::valueOf).orElse("?"));
		}
		// Not for an older tag: its DataFixer would take a full chunk of that version for an unfinished one (StoredUpgrade).
		if (stored == currentDataVersion) {
			makeFull(tag);
		}
		// everything-cubic step 15: the X/Z's surface index, from the 2D data's surface part, where vanilla's reader finds it.
		byte[] surfaceIndex = ColumnDataCodec.decode(columnData).surfaceIndex();
		if (surfaceIndex != null) {
			tag.putByteArray(SURFACE_INDEX, surfaceIndex);
		}
		return ChunkTagSplitter.splice(tag, cubeYs, sections, inMemory, currentDataVersion);
	}

	/** Q11: gives {@code tag} what a generated X/Z's 2D data does not keep ({@link #NOT_KEPT}), as vanilla needs it: a full chunk, lit. */
	static void makeFull(CompoundTag tag) {
		NOT_KEPT.forEach(tag::remove);
		tag.putString(SerializableChunkData.STATUS_TAG, ChunkTagSplitter.FULL_STATUS);
		tag.putBoolean(SerializableChunkData.IS_LIGHT_ON_TAG, true);
	}

	/**
	 * The section Ys of the cubes stored at the X/Z, ascending; empty if it is not a generated X/Z (everything-cubic step 16:
	 * what a column read asks the tickets about before it reads the cubes that belong in memory).
	 */
	public static CompletableFuture<long[]> storedCubeYs(DeepWorldStorage storage, long chunkX, long chunkZ) {
		return storage.read(chunkX, chunkZ, (columnData, cubes) -> columnData == null || !generated(columnData) ? new long[0] : cubes.ys());
	}
}
