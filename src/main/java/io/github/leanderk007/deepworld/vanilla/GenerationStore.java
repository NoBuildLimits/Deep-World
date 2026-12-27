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
import java.io.UncheckedIOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import com.mojang.logging.LogUtils;

import org.slf4j.Logger;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;

import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.phys.Vec3;

import io.github.leanderk007.deepworld.core.network.LoadOrder;
import io.github.leanderk007.deepworld.core.storage.ColumnDataCodec;
import io.github.leanderk007.deepworld.core.storage.ColumnKey;
import io.github.leanderk007.deepworld.core.storage.DeepWorldStorage;
import io.github.leanderk007.deepworld.core.storage.DeepWorldStorageError;
import io.github.leanderk007.deepworld.core.world.GenerationJobs;
import io.github.leanderk007.deepworld.core.world.GenerationJobs.Admission;
import io.github.leanderk007.deepworld.core.world.GenerationJobs.JobTable;
import io.github.leanderk007.deepworld.core.world.GenerationJobs.Status;

/**
 * What the generation jobs of one dimension share (everything-cubic step 13, Q1, Q3): the structure starts and
 * references of every X/Z, kept in its 2D data, and the jobs running ({@link GenerationJob}).
 *
 * <p>Structure starts and references are 2D data that outlive a job. An X/Z's starts are read from its 2D data where
 * its job status says they are stored ({@link Status#STRUCTURE_STARTS} or higher); otherwise they are worked out from
 * the seed, as vanilla's {@code STRUCTURE_STARTS} step does, and stored. Its references likewise
 * ({@link Status#STRUCTURE_REFERENCES}), from the starts within 8, as vanilla's {@code ChunkGenerator#createReferences}
 * does. The 2D data of an X/Z without a generated chunk holds {@code {DataVersion, structures: {starts, References}}},
 * the form of vanilla's chunk tag, so vanilla's structure checks scan it as they scan a stored chunk; a generated X/Z's
 * own chunk tag holds the same {@code structures}. Its starts there are the pristine ones (the job hands its chunk
 * back with starts read afresh): structure pieces remember what they placed (a chest, a witch), and each job places
 * them again on its own copies.
 *
 * <p>Every caller gets its own {@code StructureStart} objects ({@link #starts}): the tags are cached, never the
 * objects. Work on one X/Z runs once at a time ({@link JobTable}); a status only rises, so work done twice by a race
 * with a save writes nothing ({@link GenerationJobs#withStructures}).
 *
 * <p>Thread-safe. Called on chunk generation threads and generation job threads, off the main thread; it blocks them
 * on reads of the 2D data, which DeepWorld's I/O thread answers without waiting for any other thread
 * ({@link DeepWorldStorage#peekColumnData}). Stores do not block.
 */
public final class GenerationStore {

	private static final Logger LOGGER = LogUtils.getLogger();
	/** X/Zs whose structure tags stay cached: about two jobs' worth of starts each, a few MB at most. */
	private static final int CACHED = 16_384;
	private static final String STRUCTURES = "structures";
	private static final String DATA_VERSION = "DataVersion";

	private final ServerLevel level;
	private final ChunkGenerator generator;
	private final DeepWorldStorage storage;
	private final JobTable<CompletableFuture<CompoundTag>> startWork = new JobTable<>();
	private final JobTable<CompletableFuture<CompoundTag>> referenceWork = new JobTable<>();
	private final JobTable<CompletableFuture<GenerationJob.Result>> jobs = new JobTable<>();
	/** The repairs running in this dimension ({@link CubeRepair}), at most one per X/Z. */
	private final JobTable<CompletableFuture<GenerationJob.Result>> repairs = new JobTable<>();
	/** The sections a job generates, from the first job's proto-chunk; set once. */
	private volatile io.github.leanderk007.deepworld.core.world.VerticalExtent generatedRange;
	/** Biomes and terrain the jobs share, as copies (PERF). */
	private final JobTerrainCache terrain;
	/** Where a player is (X/Z) and looks. */
	private record Viewer(long x, long z, double lookX, double lookZ) {
	}

	/** This dimension's players, as the server thread last saw them; never changed once set; read by job threads. */
	private volatile Viewer[] viewers = new Viewer[0];
	/** Guarded by itself. The {@code structures} tag with an X/Z's starts; never changed once in. */
	private final Map<ColumnKey, CompoundTag> startTags = lru();
	/** Guarded by itself. The {@code structures} tag with an X/Z's starts and references; never changed once in. */
	private final Map<ColumnKey, CompoundTag> referenceTags = lru();

	public GenerationStore(ServerLevel level, ChunkGenerator generator, DeepWorldStorage storage) {
		this.level = level;
		this.generator = generator;
		this.storage = storage;
		this.terrain = new JobTerrainCache(level, level.palettedContainerFactory());
	}

	/** The generation store of {@code level}'s dimension. */
	public static GenerationStore of(ServerLevel level) {
		GenerationStore store = ((DeepWorldStorageOwner) level.getChunkSource().chunkMap).deepworld$generationStore();
		if (store == null) {
			throw new IllegalStateException("DeepWorld storage is not open");
		}
		return store;
	}

	/** The level whose dimension this is. */
	public ServerLevel level() {
		return level;
	}

	/** The jobs running in this dimension, at most one per X/Z. */
	JobTable<CompletableFuture<GenerationJob.Result>> jobs() {
		return jobs;
	}

	/** The repairs running in this dimension. */
	JobTable<CompletableFuture<GenerationJob.Result>> repairs() {
		return repairs;
	}

	/**
	 * The sections a generation job generates in this dimension (Q1): its proto-chunk's own height, the dense window it
	 * fills. Any thread.
	 */
	public io.github.leanderk007.deepworld.core.world.VerticalExtent generatedRange() {
		io.github.leanderk007.deepworld.core.world.VerticalExtent range = generatedRange;
		if (range == null) {
			ProtoChunk probe = new ProtoChunk(ChunkPos.ZERO, UpgradeData.EMPTY, level, level.palettedContainerFactory(), null);
			range = io.github.leanderk007.deepworld.core.world.VerticalExtent.ofSections(probe.getMinSectionY(), probe.getMaxSectionY());
			generatedRange = range;
		}
		return range;
	}

	/** The biomes and terrain the jobs of this dimension share. */
	JobTerrainCache terrain() {
		return terrain;
	}

	/** Notes where this dimension's players are and look, for the order jobs run in. Server thread, once a tick. */
	public void notePlayers() {
		viewers = level.players().stream().map(player -> {
			ChunkPos pos = player.chunkPosition();
			Vec3 look = player.getLookAngle();
			return new Viewer(pos.x(), pos.z(), look.x, look.z);
		}).toArray(Viewer[]::new);
	}

	/**
	 * When X/Z {@code key} is to be generated, lowest first: its lowest rank for a player of this dimension
	 * ({@link LoadOrder#column}); {@link Long#MAX_VALUE} without players. Any thread.
	 */
	long loadRank(ColumnKey key) {
		long lowest = Long.MAX_VALUE;
		for (Viewer viewer : viewers) {
			// Both lie inside the key, so the differences cannot overflow.
			lowest = Math.min(lowest, LoadOrder.column(key.cx() - viewer.x(), key.cz() - viewer.z(), viewer.lookX(), viewer.lookZ()));
		}
		return lowest;
	}

	/** The structure starts of X/Z {@code pos}, as new objects. Blocks; see the class comment. */
	public Map<Structure, StructureStart> starts(ChunkPos pos) {
		return SerializableChunkData.unpackStructureStart(StructurePieceSerializationContext.fromLevel(level), startsTag(pos), level.getSeed());
	}

	/** The structure references of X/Z {@code pos}: the start X/Zs (chunk nodes) of the structures that reach it. Blocks. */
	public Map<Structure, LongSet> references(ChunkPos pos) {
		return SerializableChunkData.unpackStructureReferences(level.registryAccess(), pos, referencesTag(pos));
	}

	private CompoundTag startsTag(ChunkPos pos) {
		return once(pos, startWork, startTags, Status.STRUCTURE_STARTS, () -> {
			ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY, level, level.palettedContainerFactory(), null);
			// As ChunkStatusTasks#generateStructureStarts.
			if (level.getServer().getWorldGenSettings().options().generateStructures()) {
				generator.createStructures(level.registryAccess(), level.getChunkSource().getGeneratorState(), level.structureManager(), chunk,
						level.getStructureTemplateManager(), level.dimension());
			}
			level.onStructureStartsAvailable(chunk);
			return SerializableChunkData.packStructureData(StructurePieceSerializationContext.fromLevel(level), pos, chunk.getAllStarts(), Map.of());
		});
	}

	private CompoundTag referencesTag(ChunkPos pos) {
		return once(pos, referenceWork, referenceTags, Status.STRUCTURE_REFERENCES, () -> {
			// As ChunkGenerator#createReferences: every valid start within 8 whose box reaches this X/Z's 16×16 blocks.
			long minX = pos.getMinBlockX();
			long minZ = pos.getMinBlockZ();
			Map<Structure, LongSet> references = new HashMap<>();
			for (long sourceX = pos.x() - 8; sourceX <= pos.x() + 8; sourceX++) {
				for (long sourceZ = pos.z() - 8; sourceZ <= pos.z() + 8; sourceZ++) {
					long source = ChunkPos.pack(sourceX, sourceZ);
					for (StructureStart start : starts(new ChunkPos(sourceX, sourceZ)).values()) {
						if (start.isValid() && start.getBoundingBox().intersects(minX, minZ, minX + 15, minZ + 15)) {
							references.computeIfAbsent(start.getStructure(), structure -> new LongOpenHashSet()).add(source);
						}
					}
				}
			}
			CompoundTag structures = startsTag(pos).copy();
			CompoundTag packed = SerializableChunkData.packStructureData(StructurePieceSerializationContext.fromLevel(level), pos, Map.of(), references);
			for (String key : packed.keySet()) {
				if (!key.equals("starts")) {
					structures.put(key, packed.get(key).copy());
				}
			}
			return structures;
		});
	}

	/**
	 * The {@code structures} tag of X/Z {@code pos} at {@code status}: cached, or stored, or worked out by {@code work}
	 * and stored, once at a time per X/Z.
	 */
	private CompoundTag once(ChunkPos pos, JobTable<CompletableFuture<CompoundTag>> table, Map<ColumnKey, CompoundTag> cache,
			Status status, java.util.function.Supplier<CompoundTag> work) {
		ColumnKey key = new ColumnKey(pos.x(), pos.z());
		CompoundTag cached = cached(cache, key);
		if (cached != null) {
			return cached;
		}
		Admission<CompletableFuture<CompoundTag>> admission = table.startOrJoin(key, CompletableFuture::new);
		if (!admission.started()) {
			try {
				return admission.handle().join();
			} catch (CompletionException e) {
				throw e.getCause() instanceof RuntimeException runtime ? runtime : e;
			}
		}
		try {
			CompoundTag structures = stored(pos, status);
			if (structures == null) {
				structures = work.get();
				store(pos, status, structures);
			}
			synchronized (cache) {
				cache.put(key, structures);
			}
			admission.handle().complete(structures);
			return structures;
		} catch (RuntimeException | Error e) {
			admission.handle().completeExceptionally(e);
			throw e;
		} finally {
			table.finish(key, admission.handle());
		}
	}

	private static CompoundTag cached(Map<ColumnKey, CompoundTag> cache, ColumnKey key) {
		synchronized (cache) {
			return cache.get(key);
		}
	}

	/** The stored {@code structures} tag of X/Z {@code pos}, or {@code null} if its status has not reached {@code status}. */
	private CompoundTag stored(ChunkPos pos, Status status) {
		Optional<byte[]> columnData = storage.peekColumnData(pos.x(), pos.z()).join();
		if (columnData.isEmpty()) {
			return null;
		}
		try {
			ColumnDataCodec.ColumnData data = ColumnDataCodec.decode(columnData.get());
			if (!Status.ofCode(data.jobStatus()).reached(status) || data.structures() == null) {
				return null;
			}
			CompoundTag part = NbtIo.readCompressed(new ByteArrayInputStream(data.structures()), NbtAccounter.unlimitedHeap());
			return part.getCompoundOrEmpty(STRUCTURES);
		} catch (IOException | IllegalArgumentException e) {
			DeepWorldStorageError error = new DeepWorldStorageError("Could not read the structure data of X/Z " + pos.x() + ", " + pos.z(), e);
			storage.fail(error);
			throw error;
		}
	}

	/** Stores {@code structures} as X/Z {@code pos}'s 2D data at {@code status}, unless its status is there already. Does not wait. */
	private void store(ChunkPos pos, Status status, CompoundTag structures) {
		CompoundTag part = new CompoundTag();
		part.putInt(DATA_VERSION, SharedConstants.getCurrentVersion().dataVersion().version());
		part.put(STRUCTURES, structures);
		ByteArrayOutputStream bytes = new ByteArrayOutputStream(256);
		try {
			NbtIo.writeCompressed(part, bytes);
		} catch (IOException e) {
			throw new UncheckedIOException("In-memory NBT write failed", e);
		}
		byte[] encoded = bytes.toByteArray();
		storage.updateColumnData(pos.x(), pos.z(), stored -> {
			try {
				return GenerationJobs.withStructures(stored, status, encoded);
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		}).exceptionally(error -> {
			// The storage's latch has it already; this only says what was lost. Worked out again next time.
			LOGGER.error("DeepWorld: could not store the structure data of X/Z {}, {}", pos.x(), pos.z(), error);
			return null;
		});
	}

	private static Map<ColumnKey, CompoundTag> lru() {
		return new LinkedHashMap<>(256, 0.75f, true) {
			@Override
			protected boolean removeEldestEntry(Map.Entry<ColumnKey, CompoundTag> eldest) {
				return size() > CACHED;
			}
		};
	}
}
