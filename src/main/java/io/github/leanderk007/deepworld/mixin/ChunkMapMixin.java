/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.mixin;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.datafixers.DataFixer;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.thread.BlockableEventLoop;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.TicketStorage;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import net.minecraft.world.level.entity.ChunkStatusUpdateListener;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.level.storage.LevelStorageSource;

import io.github.leanderk007.deepworld.core.storage.DeepWorldStorage;
import io.github.leanderk007.deepworld.core.storage.DeepWorldStorageError;
import io.github.leanderk007.deepworld.core.storage.StoredData;
import io.github.leanderk007.deepworld.core.world.WorldMarkerGate;
import io.github.leanderk007.deepworld.vanilla.ChunkStorageBridge;
import io.github.leanderk007.deepworld.vanilla.ChunkTagSplitter;
import io.github.leanderk007.deepworld.vanilla.DeepWorldStorageOwner;
import io.github.leanderk007.deepworld.vanilla.DimensionStorages;
import io.github.leanderk007.deepworld.vanilla.PoiStorageOwner;

/**
 * The chunk persistence seam: routes every chunk of a dimension through DeepWorld storage
 * (each 16×16×16 section on its own in {@code region3d/}, the 2D data of each X/Z in
 * {@code columns/}) instead of vanilla's {@code region/*.mca}.
 *
 * <p>Only {@code ChunkMap}'s own call sites are wrapped. {@code SimpleRegionStorage},
 * {@code IOWorker} and {@code SerializableChunkData} are left alone because POI and entity storage
 * share them. The read and write wrappers never call the original: there is no second path and no
 * {@code .mca} fallback. All targets were verified with {@code javap} against the 26.3 jar, and
 * {@code MixinTargetsTest} re-checks them on every build.
 *
 * <p><strong>SAVE:</strong> this is the save path of every chunk of every world.
 */
@Mixin(ChunkMap.class)
public abstract class ChunkMapMixin implements DeepWorldStorageOwner {

	/** One per dimension; owned by this {@code ChunkMap} from construction to {@code close}. */
	@Unique
	private DeepWorldStorage deepworld$storage;

	/**
	 * everything-cubic step 16: per column being loaded ({@code ChunkPos} long), the stored cubes that belong in memory, for
	 * the one {@code read} that chunk loading makes ({@link #deepworld$repairMissingCubes}); a column not listed is read
	 * with every cube ({@code isExistingChunkFull}). Set and taken on the server thread; read where {@code read} is called.
	 */
	@Unique
	private final java.util.Map<Long, it.unimi.dsi.fastutil.longs.LongSet> deepworld$cubesInMemory = new java.util.concurrent.ConcurrentHashMap<>();

	@Shadow
	@Final
	private PoiManager poiManager;

	@Shadow
	@Final
	private net.minecraft.world.level.chunk.status.WorldGenContext worldGenContext;

	@Shadow
	@Final
	private ServerLevel level;

	@Shadow
	@Final
	private BlockableEventLoop<Runnable> mainThreadExecutor;

	/**
	 * Goal 3 step 8d: per column ({@code ChunkPos} long), the latest write that carries cubes waiting to leave memory and
	 * is not done yet; only that write's completion may take them out. Server thread only.
	 */
	@Unique
	private final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<CompletableFuture<Void>> deepworld$writesWithCubesLeaving =
			new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();

	/** Everything-cubic step 13: what this dimension's generation jobs share; opened with the storage. */
	@Unique
	private io.github.leanderk007.deepworld.vanilla.GenerationStore deepworld$generationStore;

	@Override
	public DeepWorldStorage deepworld$storage() {
		return this.deepworld$storage;
	}

	@Override
	public io.github.leanderk007.deepworld.vanilla.GenerationStore deepworld$generationStore() {
		return this.deepworld$generationStore;
	}

	/**
	 * Target: the only constructor, at RETURN. Reason: the storage must exist exactly as long as the
	 * {@code ChunkMap} does, rooted in the dimension's own folder ({@code region3d/} and
	 * {@code columns/} sit where vanilla's {@code region/} would). The marker is checked again here
	 * so that a server start that bypasses {@code MainMixin} and the client gates still cannot open
	 * an unmarked world. Runs on the server thread while the level is being created.
	 */
	@Inject(
			method = "<init>(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess;Lcom/mojang/datafixers/DataFixer;Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplateManager;Ljava/util/concurrent/Executor;Lnet/minecraft/util/thread/BlockableEventLoop;Lnet/minecraft/world/level/chunk/LightChunkGetter;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/world/level/entity/ChunkStatusUpdateListener;Lnet/minecraft/world/level/TicketStorage;IZ)V",
			at = @At("RETURN"))
	private void deepworld$openStorage(
			ServerLevel level,
			LevelStorageSource.LevelStorageAccess access,
			DataFixer dataFixer,
			StructureTemplateManager structureManager,
			Executor executor,
			BlockableEventLoop<Runnable> mainThreadExecutor,
			LightChunkGetter chunkGetter,
			ChunkGenerator generator,
			ChunkStatusUpdateListener chunkStatusListener,
			TicketStorage ticketStorage,
			int serverViewDistance,
			boolean syncWrites,
			CallbackInfo ci) {
		Path worldRoot = access.getLevelDirectory().path();
		WorldMarkerGate.Result gate;
		try {
			gate = WorldMarkerGate.checkExisting(worldRoot);
		} catch (IOException e) {
			throw new IllegalStateException("Could not read the DeepWorld marker in '" + worldRoot + "': " + e.getMessage(), e);
		}
		if (gate.verdict() != WorldMarkerGate.Verdict.OK) {
			// Without this, chunks would be generated afresh next to data DeepWorld does not own. A vanilla world opens only
			// once its conversion has finished (MinecraftServerImportMixin, everything-cubic step 25).
			throw new IllegalStateException(gate.needsImport()
					? "The vanilla world was not converted before its levels were created. " + gate.message()
					: gate.message());
		}
		Path dimensionRoot = access.getDimensionPath(level.dimension());
		this.deepworld$storage = DimensionStorages.open(dimensionRoot, StoredData.CHUNKS);
		this.deepworld$generationStore = new io.github.leanderk007.deepworld.vanilla.GenerationStore(level, generator, this.deepworld$storage);
		// The PoiManager was created a few lines up in this constructor, with nothing read yet.
		((PoiStorageOwner) this.poiManager).deepworld$openPoiStorage(dimensionRoot);
	}

	/**
	 * Target: {@code tick(BooleanSupplier)}, at its head. Reason (everything-cubic step 13): generation jobs run where
	 * the players look and nearest to them first, and run off the main thread, where the level's player list cannot be read; once a tick the
	 * generation store notes where the players are and look. Server thread.
	 */
	@Inject(method = "tick(Ljava/util/function/BooleanSupplier;)V", at = @At("HEAD"))
	private void deepworld$notePlayersForJobs(java.util.function.BooleanSupplier haveTime, CallbackInfo ci) {
		io.github.leanderk007.deepworld.vanilla.GenerationStore store = this.deepworld$generationStore;
		if (store != null) {
			store.notePlayers();
		}
	}

	/**
	 * Target: {@code save(ChunkAccess)}, at its head. Reason (everything-cubic step 13, Q1): only a generated X/Z is stored,
	 * as cubes and 2D data with the job status {@code GENERATED}. A chunk that never became full holds nothing worth
	 * keeping: its structure data is in the 2D store already, and its generation job runs again when it is wanted. Vanilla
	 * would store it as a proto-chunk. Server thread.
	 */
	@Inject(method = "save(Lnet/minecraft/world/level/chunk/ChunkAccess;)Z", at = @At("HEAD"), cancellable = true)
	private void deepworld$onlyGeneratedChunks(ChunkAccess chunk, org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean> cir) {
		if (chunk.getPersistedStatus().getChunkType() != net.minecraft.world.level.chunk.status.ChunkType.LEVELCHUNK) {
			cir.setReturnValue(false);
		}
	}

	/** How many chunks may be between "handed over by the game" and "encoded" at once; each holds its tag in memory. */
	@Unique
	private static final int MAX_CHUNK_WRITES_ON_THEIR_WAY = 24;

	/**
	 * Target: the {@code write(ChunkPos, Supplier)} call in {@code save(ChunkAccess)}. Reason: this is
	 * where a serialised chunk leaves for the disk; vanilla's {@code handle} on the returned future
	 * still reports failures and counts the write down, which is why this never throws and reports
	 * every failure through the future. The original is not called. Runs on the server thread; the
	 * supplier and all disk work run on DeepWorld's own threads.
	 */
	@WrapOperation(
			method = "save(Lnet/minecraft/world/level/chunk/ChunkAccess;)Z",
			at = @At(
					value = "INVOKE",
					target = "Lnet/minecraft/server/level/ChunkMap;write(Lnet/minecraft/world/level/ChunkPos;Ljava/util/function/Supplier;)Ljava/util/concurrent/CompletableFuture;"))
	private CompletableFuture<Void> deepworld$write(
			ChunkMap self, ChunkPos pos, Supplier<CompoundTag> tagSupplier, Operation<CompletableFuture<Void>> original,
			@Local(argsOnly = true) ChunkAccess chunk) {
		DeepWorldStorage storage = this.deepworld$storage;
		if (storage == null) {
			return CompletableFuture.failedFuture(new DeepWorldStorageError("DeepWorld storage is not open"));
		}
		// Goal 3 step 8d, Step 1.3: the cubes the save's copy left as stored (only stored, or present and unchanged since
		// the last save) stay as stored, and nothing is written over them. Taken now, on the server thread, right
		// after the save's copy. The cubes waiting to leave memory are in the copy, so this write stores
		// them; they leave memory only once it has (deepworld$cubesWritten), never before: a write that is refused or
		// fails would otherwise lose them or bring back an older copy. A failed encode fails only this write (vanilla's
		// serialiser, the split's refusal): the cubes stay in memory, marked.
		long[] storedOnly = chunk.getCubesLeftAsStored();
		LevelChunk leaving = chunk instanceof LevelChunk levelChunk && !levelChunk.getCubesToDrop().isEmpty() ? levelChunk : null;
		Supplier<CompoundTag> withStoredOnly = storedOnly.length == 0 ? tagSupplier : () -> {
			CompoundTag tag = tagSupplier.get();
			tag.putLongArray(ChunkTagSplitter.UNLOADED_SECTIONS, storedOnly);
			return tag;
		};
		CompletableFuture<Void> written = ChunkStorageBridge.write(storage, pos.x(), pos.z(), withStoredOnly);
		// Step 1.3: what this write was to store is no longer marked as changed; if it fails, every cube counts as changed
		// again, so a later write never leaves a cube as stored that this one did not store.
		written.whenCompleteAsync((ignored, error) -> {
			if (error != null) {
				chunk.markUnsaved();
			}
		}, this.mainThreadExecutor);
		if (leaving != null) {
			long column = pos.pack();
			this.deepworld$writesWithCubesLeaving.put(column, written);
			written.whenCompleteAsync((ignored, error) -> deepworld$cubesWritten(leaving, column, written, error), this.mainThreadExecutor);
		}
		// Back-pressure. Vanilla has already started building this chunk's whole tag on a worker, and
		// when it saves everything at once (save-all, stopping) it does so for every chunk before one
		// of them is written: fine for its own small tags, but the tags of tall chunks, queued for the
		// encode thread, filled a 1 GB heap and the server never finished stopping (DW-045). So the
		// server thread waits here, between two chunks, while too many are on their way. Nothing a
		// write on its way needs runs on the server thread.
		storage.awaitWritesOnTheirWayBelow(MAX_CHUNK_WRITES_ON_THEIR_WAY);
		return written;
	}

	/**
	 * Target: the {@code SerializableChunkData.copyOf} call in {@code save(ChunkAccess)}. Reason: the copy takes the
	 * changed cubes and vanilla has already marked the chunk saved, so a copy that throws halfway (a mod's block entity)
	 * would make the next save list those cubes as stored. The chunk counts as wholly changed again before the
	 * exception goes on to vanilla's handler. Server thread.
	 */
	@WrapOperation(
			method = "save(Lnet/minecraft/world/level/chunk/ChunkAccess;)Z",
			at = @At(
					value = "INVOKE",
					target = "Lnet/minecraft/world/level/chunk/storage/SerializableChunkData;copyOf(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/chunk/ChunkAccess;)Lnet/minecraft/world/level/chunk/storage/SerializableChunkData;"))
	private SerializableChunkData deepworld$copy(ServerLevel level, ChunkAccess chunk, Operation<SerializableChunkData> original) {
		try {
			return original.call(level, chunk);
		} catch (RuntimeException | Error e) {
			chunk.markUnsaved();
			throw e;
		}
	}

	/**
	 * Goal 3 step 8d, everything-cubic step 11. Server thread, once a write of a column with cubes waiting to leave
	 * memory is done. The cubes still marked leave if that write stored them, it is the latest of the column, the column
	 * is still the level's and nothing in them changed since the save's copy: nothing in the column (it is not unsaved
	 * again: blocks, block entities, biomes and light all mark it), or, cube by cube, nothing marked in that cube and no
	 * block entity or tick in it ({@code LevelChunk#dropCubesMarkedForDrop}), so that a busy cube elsewhere in the column
	 * does not keep the others in memory. The rest stay in memory, marked: a later write decides, a failed one (refused,
	 * latched, closed or not encodable) leaves them in memory, and a changed column is already back on vanilla's list of
	 * columns to save soon (its unsaved listener, {@code ChunkMap#setChunkUnsaved}), whose write decides again.
	 */
	@Unique
	private void deepworld$cubesWritten(LevelChunk chunk, long column, CompletableFuture<Void> written, Throwable error) {
		if (!this.deepworld$writesWithCubesLeaving.remove(column, written) || error != null) {
			return;
		}
		// The column's view, full or kept only for its neighbours' generation (levels 34–44): its cubes leave there too.
		if (io.github.leanderk007.deepworld.vanilla.cube.CubeLoading.columnView(this.level, chunk.getPos().x(), chunk.getPos().z()) != chunk) {
			return;
		}
		chunk.dropCubesMarkedForDrop(!chunk.isUnsaved());
	}

	/**
	 * Target: the {@code wasAccessibleSinceLastSave()} call in {@code saveChunkIfNeeded(ChunkHolder, long)}, the eager
	 * and periodic save of one column. Reason (everything-cubic step 11): vanilla saves a column there only if it was full
	 * since its last save, but a column kept only for its neighbours' generation (levels 34–44) still holds cubes, and a
	 * cube that leaves memory goes after the save that stores it ({@link #deepworld$cubesWritten}); without this it would
	 * stay in memory until the column unloads or is full again. Such a column is saved when it has cubes waiting to leave.
	 * Server thread.
	 */
	@WrapOperation(
			method = "saveChunkIfNeeded(Lnet/minecraft/server/level/ChunkHolder;J)Z",
			at = @At(
					value = "INVOKE",
					target = "Lnet/minecraft/server/level/ChunkHolder;wasAccessibleSinceLastSave()Z"))
	private boolean deepworld$savedForLeavingCubes(net.minecraft.server.level.ChunkHolder holder, Operation<Boolean> original) {
		return original.call(holder)
				|| holder.getLatestChunk() instanceof LevelChunk chunk && !chunk.getCubesToDrop().isEmpty();
	}

	/**
	 * Target: the {@code read(ChunkPos)} call in {@code readChunk(ChunkPos)}. Reason: both chunk
	 * loading and {@code isExistingChunkFull} go through it. The returned tag already has its block
	 * states spliced in and what an older game stored upgraded ({@link io.github.leanderk007.deepworld.vanilla.StoredUpgrade},
	 * on a background thread), so vanilla's own upgrade step has nothing to do and its parser sees an ordinary chunk tag. A failure is
	 * a {@code DeepWorldStorageError}, which vanilla treats as fatal instead of generating a new
	 * chunk. The original is not called. Called on the server thread; the work runs on DeepWorld's
	 * I/O thread.
	 */
	@WrapOperation(
			method = "readChunk(Lnet/minecraft/world/level/ChunkPos;)Ljava/util/concurrent/CompletableFuture;",
			at = @At(
					value = "INVOKE",
					target = "Lnet/minecraft/server/level/ChunkMap;read(Lnet/minecraft/world/level/ChunkPos;)Ljava/util/concurrent/CompletableFuture;"))
	private CompletableFuture<Optional<CompoundTag>> deepworld$read(
			ChunkMap self, ChunkPos pos, Operation<CompletableFuture<Optional<CompoundTag>>> original) {
		DeepWorldStorage storage = this.deepworld$storage;
		if (storage == null) {
			return CompletableFuture.failedFuture(new DeepWorldStorageError("DeepWorld storage is not open"));
		}
		// The generated range: a generated X/Z's missing cubes there are noted for repair (deepworld$repairMissingCubes).
		io.github.leanderk007.deepworld.vanilla.GenerationStore store = this.deepworld$generationStore;
		it.unimi.dsi.fastutil.longs.LongSet inMemory = this.deepworld$cubesInMemory.get(pos.pack());
		return ChunkStorageBridge.read(storage, pos.x(), pos.z(),
				SharedConstants.getCurrentVersion().dataVersion().version(), store == null ? null : store.generatedRange(),
				inMemory == null ? null : inMemory::contains)
				.thenApplyAsync(read -> read.map(tag -> io.github.leanderk007.deepworld.vanilla.StoredUpgrade.of(this.level).chunk(tag, pos.x(), pos.z())),
						net.minecraft.util.Util.backgroundExecutor().forName("upgradeChunk"));
	}

	/**
	 * Target: the {@code readChunk(ChunkPos)} call in {@code scheduleChunkLoad(ChunkPos)}. Reason (everything-cubic step
	 * 13, Q1): a generated X/Z whose storage lost cubes of its generated range gets them back from its generation job
	 * before vanilla reads the tag, installed only where no cube is stored ({@link io.github.leanderk007.deepworld.vanilla.CubeRepair}).
	 * Only chunk loading repairs; {@code isExistingChunkFull} reads the tag as stored. The job runs on a job thread.
	 */
	@WrapOperation(
			method = "scheduleChunkLoad(Lnet/minecraft/world/level/ChunkPos;)Ljava/util/concurrent/CompletableFuture;",
			at = @At(
					value = "INVOKE",
					target = "Lnet/minecraft/server/level/ChunkMap;readChunk(Lnet/minecraft/world/level/ChunkPos;)Ljava/util/concurrent/CompletableFuture;"))
	private CompletableFuture<Optional<CompoundTag>> deepworld$repairMissingCubes(
			ChunkMap self, ChunkPos pos, Operation<CompletableFuture<Optional<CompoundTag>>> original) {
		// everything-cubic step 16 (taking over from step 11b): only the stored cubes a ticket keeps in memory are read with the
		// column; the others stay in storage (sky light sources and heightmaps come from the X/Z's index), and the tickets
		// bring them in when they belong in memory (CubeLoading#attach). Their Ys are read first (I/O thread), then asked
		// about on the server thread, as vanilla's own load steps run there.
		DeepWorldStorage storage = this.deepworld$storage;
		CompletableFuture<Optional<CompoundTag>> read = storage == null
				? original.call(self, pos)
				: ChunkStorageBridge.storedCubeYs(storage, pos.x(), pos.z()).thenComposeAsync(stored -> {
					it.unimi.dsi.fastutil.longs.LongSet inMemory = deepworld$cubesInMemory(pos, stored);
					if (inMemory != null) {
						this.deepworld$cubesInMemory.put(pos.pack(), inMemory);
					}
					try {
						return original.call(self, pos);
					} finally {
						this.deepworld$cubesInMemory.remove(pos.pack());
					}
				}, this.mainThreadExecutor);
		return read.thenCompose(tag -> io.github.leanderk007.deepworld.vanilla.CubeRepair.repair(this.worldGenContext, pos, tag));
	}

	/**
	 * everything-cubic step 16: of the cubes {@code stored} at column {@code pos}, those whose cube tickets keep them in memory
	 * now; {@code null} (all) while the tickets do not know the dimension's extent. Server thread.
	 */
	@Unique
	private it.unimi.dsi.fastutil.longs.LongSet deepworld$cubesInMemory(ChunkPos pos, long[] stored) {
		io.github.leanderk007.deepworld.vanilla.cube.CubeTickets tickets = io.github.leanderk007.deepworld.vanilla.cube.CubeQueries.tickets(this.level);
		if (tickets.extent() == null) {
			return null;
		}
		it.unimi.dsi.fastutil.longs.LongSet inMemory = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
		for (long sectionY : stored) {
			if (tickets.isCubeResident(net.minecraft.core.SectionPos.asLong(pos.x(), sectionY, pos.z()))) {
				inMemory.add(sectionY);
			}
		}
		return inMemory;
	}

	/**
	 * Target: the {@code synchronize(boolean)} call in {@code saveAllChunks(boolean)}. Reason: vanilla
	 * joins the returned future, so combining it with DeepWorld's makes {@code /save-all flush} and a
	 * clean shutdown wait until DeepWorld's data is on disk too. The original is still called: vanilla's
	 * own worker may have data of its own to flush; the POI storage is joined below. PERF: the
	 * server thread waits for the DeepWorld flush here, as it does for vanilla's.
	 */
	@WrapOperation(
			method = "saveAllChunks(Z)V",
			at = @At(
					value = "INVOKE",
					target = "Lnet/minecraft/server/level/ChunkMap;synchronize(Z)Ljava/util/concurrent/CompletableFuture;"))
	private CompletableFuture<Void> deepworld$synchronise(
			ChunkMap self, boolean flush, Operation<CompletableFuture<Void>> original) {
		CompletableFuture<Void> vanilla = original.call(self, flush);
		DeepWorldStorage storage = this.deepworld$storage;
		if (storage == null) {
			return vanilla;
		}
		// Points of interest too: vanilla has flushed them into their storage just before this call,
		// and never waits for its own POI worker here. DeepWorld does, so that what a flush promises
		// holds for all three kinds of data (entities are joined in EntityStorageMixin).
		DeepWorldStorage poi = ((PoiStorageOwner) this.poiManager).deepworld$poiStorage();
		CompletableFuture<Void> poiDone = poi == null ? CompletableFuture.completedFuture(null) : poi.synchronise(flush);
		return CompletableFuture.allOf(vanilla, storage.synchronise(flush), poiDone);
	}

	/**
	 * Target: the whole of {@code close()}. Reason: the DeepWorld storage must be closed after
	 * vanilla's dispatchers and worker, on the normal and on the exception path alike; wrapping the
	 * method with try/finally covers both, where an inject at RETURN would miss the exception path.
	 * Runs on the server thread and waits for the final flush: this is what makes save-and-quit
	 * durable.
	 */
	@WrapMethod(method = "close()V")
	private void deepworld$close(Operation<Void> original) {
		try {
			original.call();
		} finally {
			DimensionStorages.close(this.deepworld$storage);
		}
	}
}
