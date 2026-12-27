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

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.storage.ChunkScanAccess;

import io.github.leanderk007.deepworld.core.storage.DeepWorldStorage;
import io.github.leanderk007.deepworld.vanilla.ChunkStorageBridge;
import io.github.leanderk007.deepworld.vanilla.DeepWorldStorageOwner;
import io.github.leanderk007.deepworld.vanilla.SpawnCubes;

/**
 * Routes vanilla's chunk scanner to DeepWorld storage, and counts cubes for the mob cap.
 *
 * <p>Target: the {@code ChunkMap#chunkScanner()} call in {@code ServerChunkCache#chunkScanner()},
 * the only place the scanner of a dimension's chunk storage is handed out ({@code ServerLevel}
 * gives it to its {@code StructureCheck}). Reason: the scanner reads a stored chunk's structure
 * starts without loading the chunk, for {@code /locate}, explorer maps and eyes of ender. Vanilla's
 * own scanner reads {@code region/*.mca}, which a DeepWorld world does not have, so every chunk
 * would look as if it had never been saved and the answer would be worked out from the seed alone:
 * wrong wherever the stored world differs from what the generator would make today.
 *
 * <p>The call is wrapped here, not in {@code SimpleRegionStorage}, where {@code chunkScanner()}
 * is declared: POI and entity storage share that class and have their own DeepWorld storage,
 * so the scanner must not be redirected for them. The original is not called. The returned
 * scanner may be used from any thread; see {@link ChunkStorageBridge#scan}.
 */
@Mixin(ServerChunkCache.class)
public abstract class ServerChunkCacheMixin {

	@Shadow
	@Final
	private ServerLevel level;

	/**
	 * Target: the {@code DistanceManager#getNaturalSpawnChunkCount()} call in {@code tickChunks}, whose
	 * result becomes the spawn state's {@code spawnableChunkCount}. Reason: the mob cap counts cubes
	 * within 8 of a player instead of chunks (Goal 3, "Spawning"); {@code NaturalSpawnerSpawnStateMixin}
	 * divides by 4 913 instead of 289. The original is not called. Server thread, once a tick.
	 */
	@WrapOperation(
			method = "tickChunks(Lnet/minecraft/util/profiling/ProfilerFiller;)V",
			at = @At(
					value = "INVOKE",
					target = "Lnet/minecraft/server/level/DistanceManager;getNaturalSpawnChunkCount()I"))
	private int deepworld$cubesNearPlayers(DistanceManager distanceManager, Operation<Integer> original) {
		return SpawnCubes.cubesNearPlayers(this.level);
	}

	@WrapOperation(
			method = "chunkScanner()Lnet/minecraft/world/level/chunk/storage/ChunkScanAccess;",
			at = @At(
					value = "INVOKE",
					target = "Lnet/minecraft/server/level/ChunkMap;chunkScanner()Lnet/minecraft/world/level/chunk/storage/ChunkScanAccess;"))
	private ChunkScanAccess deepworld$scanDeepWorldStorage(ChunkMap chunkMap, Operation<ChunkScanAccess> original) {
		DeepWorldStorageOwner owner = (DeepWorldStorageOwner) chunkMap;
		return (pos, visitor) -> {
			// Looked up per scan: the scanner is handed out while the level is still being built.
			DeepWorldStorage storage = owner.deepworld$storage();
			if (storage == null) {
				return java.util.concurrent.CompletableFuture.failedFuture(
						new IllegalStateException("DeepWorld storage is not open"));
			}
			return ChunkStorageBridge.scan(storage, pos.x(), pos.z(), visitor);
		};
	}
}
