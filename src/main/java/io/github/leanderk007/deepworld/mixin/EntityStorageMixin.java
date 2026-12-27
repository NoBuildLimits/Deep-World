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

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.logging.LogUtils;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import org.slf4j.Logger;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.SharedConstants;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.ProblemReporter;
import net.minecraft.util.thread.ConsecutiveExecutor;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.storage.EntityStorage;
import net.minecraft.world.level.chunk.storage.SimpleRegionStorage;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.level.storage.ValueInput;

import io.github.leanderk007.deepworld.core.storage.DeepWorldStorage;
import io.github.leanderk007.deepworld.core.storage.DeepWorldStorageError;
import io.github.leanderk007.deepworld.core.storage.StoredData;
import io.github.leanderk007.deepworld.vanilla.CubeStorageBridge;
import io.github.leanderk007.deepworld.vanilla.DimensionStorages;
import io.github.leanderk007.deepworld.vanilla.cube.CubeEntityStorage;

/**
 * The entity persistence seam: routes the entities of a dimension through DeepWorld storage
 * ({@code entities3d/}, one part per 16×16×16 section, with no column part) instead of
 * vanilla's {@code entities/*.mca}.
 *
 * <p>Everything-cubic step 18: entities are loaded and stored per cube. The patched
 * {@code PersistentEntitySectionManager} calls {@code loadCubeEntities} and {@code storeCubeEntities}
 * ({@code EntityPersistentStorage}'s DeepWorld methods), which this mixin adds to {@code EntityStorage}.
 * Each cube's part is a complete vanilla entity tag ({@code DataVersion}, {@code Position},
 * {@code Entities}) of that cube's entities alone, read and upgraded on its own with vanilla's own
 * upgrade step: cubes stored by different game versions in one X/Z load side by side. A part stored by
 * a newer game fails closed.
 *
 * <p>Vanilla's per-column path ({@code loadEntities}, {@code storeEntities}) is no longer used by the game;
 * its calls into {@code SimpleRegionStorage} are wrapped to fail, never to fall back to {@code .mca} files
 * and never to write a column over cubes saved on their own. {@code SimpleRegionStorage} and
 * {@code IOWorker} are left alone; {@code SimpleRegionStorage} still serves the upgrade step.
 *
 * <p>SAVE: this is the save path of every entity of every world.
 */
@Mixin(EntityStorage.class)
public abstract class EntityStorageMixin implements CubeEntityStorage {

	@Unique
	private static final Logger DEEPWORLD_LOGGER = LogUtils.getLogger();

	@Shadow
	@Final
	private ServerLevel level;

	@Shadow
	@Final
	private SimpleRegionStorage simpleRegionStorage;

	@Shadow
	@Final
	private ConsecutiveExecutor entityDeserializerQueue;

	/** One per dimension; owned by this {@code EntityStorage} from construction to {@code close}. */
	@Unique
	private DeepWorldStorage deepworld$storage;

	/**
	 * Cubes known to hold no entities: read with none, or stored with none (vanilla's {@code emptyChunks}, per cube). A cube
	 * stored empty again is not written again. Only cubes whose entities are in memory: an entry goes when the cube's
	 * entities are unloaded ({@link #deepworld$cubeEntitiesUnloaded}), so the set does not grow with every cube ever
	 * loaded (vanilla never empties its set; per cube that would break the 1 GB target). A missing entry only costs a
	 * read, which waits for the cube's pending write. Server thread only (the load's continuation runs on the entity
	 * deserialiser queue, which is the server thread).
	 */
	@Unique
	private final LongOpenHashSet deepworld$emptyCubes = new LongOpenHashSet();

	/**
	 * Target: the only constructor, at RETURN. Reason: the storage must exist as long as the
	 * {@code EntityStorage} does. It is rooted in the dimension's own folder, worked out exactly as
	 * vanilla does for {@code entities/}. Runs on the server thread while the level is being created;
	 * by then {@code ServerLevel} has set its server. The marker is not checked here: the
	 * {@code ChunkMap} of the same level is created right after and refuses an unmarked world.
	 */
	@Inject(
			method = "<init>(Lnet/minecraft/world/level/chunk/storage/SimpleRegionStorage;Lnet/minecraft/server/level/ServerLevel;Ljava/util/concurrent/Executor;)V",
			at = @At("RETURN"))
	private void deepworld$openStorage(SimpleRegionStorage simpleRegionStorage, ServerLevel level, Executor mainThreadExecutor,
			CallbackInfo ci) {
		Path worldRoot = level.getServer().getWorldPath(LevelResource.ROOT).normalize();
		Path dimensionRoot = DimensionType.getStorageFolder(level.dimension(), worldRoot);
		this.deepworld$storage = DimensionStorages.open(dimensionRoot, StoredData.ENTITIES);
	}

	/**
	 * Everything-cubic step 18 (implements {@code EntityPersistentStorage#loadCubeEntities}): the entities of one cube, as
	 * vanilla's {@code loadEntities} reads a column's: the position checked, the tag upgraded on its own, the entities
	 * parsed on the entity deserialiser queue (the server thread). A read failure fails the future: the manager then
	 * leaves the cube's entities pending, so they are never saved over, and the storage's latch refuses further writes.
	 * Server thread; the read runs on DeepWorld's I/O thread.
	 */
	public CompletableFuture<List<Entity>> loadCubeEntities(long cubeKey) {
		DeepWorldStorage storage = this.deepworld$storage;
		if (storage == null) {
			return CompletableFuture.failedFuture(new DeepWorldStorageError("DeepWorld entity storage is not open"));
		}
		if (this.deepworld$emptyCubes.contains(cubeKey)) {
			return CompletableFuture.completedFuture(List.of());
		}
		long x = SectionPos.x(cubeKey);
		long y = SectionPos.y(cubeKey);
		long z = SectionPos.z(cubeKey);
		ChunkPos pos = new ChunkPos(x, z);
		CompletableFuture<Optional<CompoundTag>> read = CubeStorageBridge.readCube(storage, x, y, z,
				SharedConstants.getCurrentVersion().dataVersion().version());
		read.exceptionally(t -> {
			DEEPWORLD_LOGGER.error("Failed to load the entities of cube {}", SectionPos.of(cubeKey), t);
			this.level.getServer().reportChunkLoadFailure(t, this.simpleRegionStorage.storageInfo(), pos);
			return null;
		});
		return read.thenApplyAsync(tag -> {
			if (tag.isEmpty()) {
				this.deepworld$emptyCubes.add(cubeKey);
				return List.<Entity>of();
			}
			ChunkPos storedPos = tag.get().read("Position", ChunkPos.CODEC).orElse(null);
			if (!pos.equals(storedPos)) {
				DEEPWORLD_LOGGER.error("The entities of cube {} were stored for chunk {}; loading them where they are stored",
						SectionPos.of(cubeKey), storedPos);
			}
			CompoundTag upgraded = this.simpleRegionStorage.upgradeChunkTag(tag.get(), -1);
			try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(ChunkAccess.problemPath(pos), DEEPWORLD_LOGGER)) {
				ValueInput root = TagValueInput.create(reporter, this.level.registryAccess(), upgraded);
				return EntityType.loadEntitiesRecursive(root.childrenListOrEmpty("Entities"), this.level, EntitySpawnReason.LOAD).toList();
			}
		}, this.entityDeserializerQueue::schedule);
	}

	/**
	 * Everything-cubic step 18 (implements {@code EntityPersistentStorage#storeCubeEntities}): the entities of one cube, as
	 * vanilla's {@code storeEntities} writes a column's, stored as that cube's part alone; none: the cube's part goes
	 * (once: a cube known to be empty is not written again). Never throws; a failed write is reported as vanilla's.
	 * Server thread; compressing and disk work run on DeepWorld's own threads.
	 */
	public void storeCubeEntities(long cubeKey, List<Entity> entities) {
		long x = SectionPos.x(cubeKey);
		long y = SectionPos.y(cubeKey);
		long z = SectionPos.z(cubeKey);
		ChunkPos pos = new ChunkPos(x, z);
		CompoundTag cubeTag = null;
		if (entities.isEmpty()) {
			if (!this.deepworld$emptyCubes.add(cubeKey)) {
				return;
			}
		} else {
			try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(ChunkAccess.problemPath(pos), DEEPWORLD_LOGGER)) {
				ListTag saved = new ListTag();
				for (Entity entity : entities) {
					TagValueOutput output = TagValueOutput.createWithContext(reporter.forChild(entity.problemPath()), entity.registryAccess());
					if (entity.save(output)) {
						saved.add(output.buildResult());
					}
				}
				cubeTag = NbtUtils.addCurrentDataVersion(new CompoundTag());
				cubeTag.put("Entities", saved);
				cubeTag.store("Position", ChunkPos.CODEC, pos);
			}
			this.deepworld$emptyCubes.remove(cubeKey);
		}
		DeepWorldStorage storage = this.deepworld$storage;
		CompletableFuture<Void> write = storage == null
				? CompletableFuture.failedFuture(new DeepWorldStorageError("DeepWorld entity storage is not open"))
				: CubeStorageBridge.writeCube(storage, x, y, z, cubeTag);
		write.exceptionally(t -> {
			DEEPWORLD_LOGGER.error("Failed to store the entities of cube {}", SectionPos.of(cubeKey), t);
			this.level.getServer().reportChunkSaveFailure(t, this.simpleRegionStorage.storageInfo(), pos);
			return null;
		});
	}

	/**
	 * The entities of cube {@code cubeKey} were stored and have left memory (from
	 * {@code PersistentEntitySectionManagerCubeMixin}): it is no longer remembered as empty. Server thread.
	 */
	@Override
	public void deepworld$cubeEntitiesUnloaded(long cubeKey) {
		this.deepworld$emptyCubes.remove(cubeKey);
	}

	/**
	 * Target: the {@code read(ChunkPos)} call in {@code loadEntities}. Reason: entities are read per cube
	 * ({@link #loadCubeEntities}); a column read would mix cubes stored on their own. Fails; vanilla then reports the
	 * failure and returns nothing for the column. The original is not called: no {@code .mca} fallback.
	 */
	@WrapOperation(
			method = "loadEntities(Lnet/minecraft/world/level/ChunkPos;)Ljava/util/concurrent/CompletableFuture;",
			at = @At(
					value = "INVOKE",
					target = "Lnet/minecraft/world/level/chunk/storage/SimpleRegionStorage;read(Lnet/minecraft/world/level/ChunkPos;)Ljava/util/concurrent/CompletableFuture;"))
	private CompletableFuture<Optional<CompoundTag>> deepworld$read(
			SimpleRegionStorage vanilla, ChunkPos pos, Operation<CompletableFuture<Optional<CompoundTag>>> original) {
		return CompletableFuture.failedFuture(deepworld$noColumns(pos));
	}

	/**
	 * Target: the {@code write(ChunkPos, CompoundTag)} call in {@code storeEntities}. Reason: entities are stored per cube
	 * ({@link #storeCubeEntities}); a column write would replace every cube of the X/Z. Fails, as above.
	 */
	@WrapOperation(
			method = "storeEntities(Lnet/minecraft/world/level/entity/ChunkEntities;)V",
			at = @At(
					value = "INVOKE",
					target = "Lnet/minecraft/world/level/chunk/storage/SimpleRegionStorage;write(Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/nbt/CompoundTag;)Ljava/util/concurrent/CompletableFuture;"))
	private CompletableFuture<Void> deepworld$write(
			SimpleRegionStorage vanilla, ChunkPos pos, CompoundTag tag, Operation<CompletableFuture<Void>> original) {
		return CompletableFuture.failedFuture(deepworld$noColumns(pos));
	}

	/**
	 * Target: the {@code write(ChunkPos, Supplier)} call in {@code storeEntities} ("no entities"). Reason and answer as
	 * for {@link #deepworld$write}. The supplier is not called.
	 */
	@WrapOperation(
			method = "storeEntities(Lnet/minecraft/world/level/entity/ChunkEntities;)V",
			at = @At(
					value = "INVOKE",
					target = "Lnet/minecraft/world/level/chunk/storage/SimpleRegionStorage;write(Lnet/minecraft/world/level/ChunkPos;Ljava/util/function/Supplier;)Ljava/util/concurrent/CompletableFuture;"))
	private CompletableFuture<Void> deepworld$writeEmpty(
			SimpleRegionStorage vanilla, ChunkPos pos, Supplier<CompoundTag> empty, Operation<CompletableFuture<Void>> original) {
		return CompletableFuture.failedFuture(deepworld$noColumns(pos));
	}

	@Unique
	private static DeepWorldStorageError deepworld$noColumns(ChunkPos pos) {
		return new DeepWorldStorageError("DeepWorld stores entities per cube; the entities of column " + pos
				+ " are not read or written as a column");
	}

	/**
	 * Target: the {@code synchronize(boolean)} call in {@code flush}. Reason: vanilla joins the
	 * returned future, so combining it with DeepWorld's makes a save, {@code /save-all flush} and a
	 * clean shutdown wait until the entities are stored (and, with {@code flush}, on disk). The
	 * original is still called; it has nothing to write. PERF: the server thread waits here, as it
	 * does for vanilla's worker.
	 */
	@WrapOperation(
			method = "flush(Z)V",
			at = @At(
					value = "INVOKE",
					target = "Lnet/minecraft/world/level/chunk/storage/SimpleRegionStorage;synchronize(Z)Ljava/util/concurrent/CompletableFuture;"))
	private CompletableFuture<Void> deepworld$synchronise(
			SimpleRegionStorage vanilla, boolean flush, Operation<CompletableFuture<Void>> original) {
		CompletableFuture<Void> vanillaDone = original.call(vanilla, flush);
		DeepWorldStorage storage = this.deepworld$storage;
		return storage == null ? vanillaDone : CompletableFuture.allOf(vanillaDone, storage.synchronise(flush));
	}

	/**
	 * Target: the {@code SimpleRegionStorage#close()} call in {@code close}. Reason: the DeepWorld
	 * storage is closed with it, on the normal and on the exception path alike. Server thread; waits
	 * for the final flush.
	 */
	@WrapOperation(
			method = "close()V",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/chunk/storage/SimpleRegionStorage;close()V"))
	private void deepworld$close(SimpleRegionStorage vanilla, Operation<Void> original) {
		try {
			original.call(vanilla);
		} finally {
			DimensionStorages.close(this.deepworld$storage);
		}
	}
}
