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
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.level.ChunkPos;

import io.github.leanderk007.deepworld.core.storage.DeepWorldStorage;
import io.github.leanderk007.deepworld.core.storage.DeepWorldStorageError;

/**
 * Moves vanilla's entity and point-of-interest tags in and out of a {@link DeepWorldStorage}
 * (of kind {@code ENTITIES} or {@code POI}); the counterpart of {@link ChunkStorageBridge} for
 * the data vanilla kept in {@code entities/} and {@code poi/}.
 *
 * <p>Stored form (storage format 7): every section part of {@link CubeTagSplitter} is one
 * {@link NbtIo#writeCompressed} payload, and nothing else is stored. Each part is a complete vanilla
 * tag of its own, {@code DataVersion} included, so a cube can be written and read on its own
 * ({@link #writeCube}, {@link #readCube}; everything-cubic step 18: entities and points of interest
 * are saved per cube) and is upgraded on its own afterwards. The column read and write ({@link #read},
 * {@link #write}) are no longer used by the game; they stay for whole vanilla tags (the import,
 * step 25). A save of a column replaces all of its sections: those it has no part for are no longer
 * there, so "nothing there any more" is a save with no part at all.
 *
 * <p>Other game versions: as for chunks, a tag is handed back with the {@code DataVersion} it was
 * stored with and vanilla's own upgrade step, which follows every read, brings it up to date. A
 * tag stored by a <em>newer</em> game than the running one fails closed.
 *
 * <p>Every read, decode or splice failure reaches the caller as a {@link DeepWorldStorageError}
 * through the storage, which also trips its fail-closed latch. Stateless; the encode step runs on
 * the storage's encode thread and the decode step on its I/O thread.
 */
public final class CubeStorageBridge {

	private static final String DATA_VERSION = "DataVersion";

	private CubeStorageBridge() {
	}

	/**
	 * Stores {@code tag} as the data of column {@code (chunkX, chunkZ)}, replacing every section
	 * stored there before; {@code null} stores "no data" (vanilla's way of saying a chunk has no
	 * entities any more): no section at all. Never throws: every failure is in the returned future.
	 */
	public static CompletableFuture<Void> write(DeepWorldStorage storage, long chunkX, long chunkZ, CompoundTag tag,
			CubeTagSplitter.Kind kind) {
		return storage.write(chunkX, chunkZ, () -> encode(tag == null ? new CompoundTag() : tag, kind));
	}

	/**
	 * Reads the data of a column as vanilla wrote it; empty if no section of it is stored (never
	 * stored, or "no data" stored last: to vanilla the two are the same, its own region files drop
	 * such a chunk).
	 *
	 * @param currentDataVersion the running game's data version; data stored by a newer one fails closed
	 */
	public static CompletableFuture<Optional<CompoundTag>> read(DeepWorldStorage storage, long chunkX, long chunkZ,
			int currentDataVersion, CubeTagSplitter.Kind kind) {
		return storage.read(chunkX, chunkZ, (columnData, cubes) -> {
			Optional<CompoundTag> tag = kind.splice(cubes.ys(), sectionY -> {
				byte[] payload = cubes.read(sectionY);
				return payload == null ? null : decompress(payload);
			});
			if (tag.isPresent()) {
				int stored = tag.get().getIntOr(DATA_VERSION, -1);
				if (stored > currentDataVersion) {
					throw new IOException("The " + storage.data().label() + " of chunk " + chunkX + ", " + chunkZ
							+ " were stored with data version " + stored + ", by a newer version of the game than this one"
							+ " (data version " + currentDataVersion + "); they are not loaded");
				}
			}
			return tag;
		});
	}

	/**
	 * Stores {@code tag}, a complete vanilla tag of its own ({@code DataVersion} included), as the data of cube
	 * {@code (chunkX, sectionY, chunkZ)} alone, leaving every other cube of the X/Z as stored (everything-cubic step 18);
	 * {@code null} stores "no data": the cube is no longer there. Never throws: every failure is in the returned future.
	 */
	public static CompletableFuture<Void> writeCube(DeepWorldStorage storage, long chunkX, long sectionY, long chunkZ, CompoundTag tag) {
		return storage.writeCube(chunkX, sectionY, chunkZ, () -> tag == null ? null : compress(tag));
	}

	/**
	 * Reads the data of one cube as {@link #writeCube} stored it, with the {@code DataVersion} it was stored with: each
	 * cube is upgraded on its own afterwards, so cubes stored by different game versions in one X/Z load side by side.
	 * Empty if the cube has no data.
	 *
	 * @param currentDataVersion the running game's data version; data stored by a newer one fails closed
	 */
	public static CompletableFuture<Optional<CompoundTag>> readCube(DeepWorldStorage storage, long chunkX, long sectionY, long chunkZ,
			int currentDataVersion) {
		return storage.readCube(chunkX, sectionY, chunkZ).thenApply(payload -> {
			if (payload.isEmpty()) {
				return Optional.<CompoundTag>empty();
			}
			CompoundTag tag;
			try {
				tag = decompress(payload.get());
			} catch (IOException e) {
				DeepWorldStorageError error = new DeepWorldStorageError("Could not read the stored " + storage.data().label() + " of cube "
						+ chunkX + ", " + sectionY + ", " + chunkZ + ": " + e, e);
				storage.fail(error);
				throw error;
			}
			int stored = tag.getIntOr(DATA_VERSION, -1);
			if (stored > currentDataVersion) {
				DeepWorldStorageError error = new DeepWorldStorageError("The " + storage.data().label() + " of cube " + chunkX + ", "
						+ sectionY + ", " + chunkZ + " were stored with data version " + stored + ", by a newer version of the game than"
						+ " this one (data version " + currentDataVersion + "); they are not loaded");
				storage.fail(error);
				throw error;
			}
			return Optional.of(tag);
		});
	}

	/**
	 * Everything-cubic step 18: the cube storage of the points of interest over {@code storage}, for the patched
	 * {@code SectionStorage}: one cube's tag read ({@link #readCube}) or written ({@link #writeCube}) on its own, and the
	 * cubes an X/Z has stored looked up in the storage's index without reading them. Thread-safe; the futures complete on
	 * DeepWorld's threads.
	 */
	public static net.minecraft.world.level.chunk.storage.SectionStorage.CubeStorage cubeStorage(DeepWorldStorage storage) {
		int currentDataVersion = SharedConstants.getCurrentVersion().dataVersion().version();
		return new net.minecraft.world.level.chunk.storage.SectionStorage.CubeStorage() {
			@Override
			public CompletableFuture<long[]> storedSectionYs(ChunkPos pos) {
				return storage.read(pos.x(), pos.z(), (columnData, cubes) -> cubes.ys());
			}

			@Override
			public CompletableFuture<Optional<CompoundTag>> readCube(long sectionX, long sectionY, long sectionZ) {
				return CubeStorageBridge.readCube(storage, sectionX, sectionY, sectionZ, currentDataVersion);
			}

			@Override
			public CompletableFuture<Void> writeCube(long sectionX, long sectionY, long sectionZ, CompoundTag tag) {
				return CubeStorageBridge.writeCube(storage, sectionX, sectionY, sectionZ, tag);
			}
		};
	}

	/** Tag to payloads. Encode thread. */
	static DeepWorldStorage.CubeWrites encode(CompoundTag tag, CubeTagSplitter.Kind kind) {
		Map<Long, byte[]> sections = new LinkedHashMap<>();
		kind.split(tag).forEach((y, section) -> sections.put(y, compress(section)));
		return new DeepWorldStorage.CubeWrites(sections, Set.of(), null);
	}

	static byte[] compress(CompoundTag tag) {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream(1024);
		try {
			NbtIo.writeCompressed(tag, bytes);
		} catch (IOException e) {
			throw new IllegalStateException("In-memory NBT write failed", e);
		}
		return bytes.toByteArray();
	}

	static CompoundTag decompress(byte[] payload) throws IOException {
		return NbtIo.readCompressed(new ByteArrayInputStream(payload), NbtAccounter.unlimitedHeap());
	}
}
