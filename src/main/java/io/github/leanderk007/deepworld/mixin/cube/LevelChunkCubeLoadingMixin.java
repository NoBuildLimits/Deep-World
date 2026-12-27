/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.mixin.cube;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;

import io.github.leanderk007.deepworld.vanilla.cube.CubeLoading;
import io.github.leanderk007.deepworld.vanilla.cube.CubeQueries;

/**
 * A full server column can bring its stored cubes in, and its cubes are matched to their levels
 * (Goal 3 step 8d).
 *
 * <p>Target: the end of {@code LevelChunk#runPostLoad}, which {@code ChunkMap} calls on the server
 * thread each time a column becomes full, from storage, from generation, or again after it was only
 * kept for its neighbours. Reason: from then on the column answers block requests, and cube levels
 * may have changed while it was not full.
 *
 * <p>Also (everything-cubic step 18): a block entity ticks where its own cube has its entities loaded.
 */
@Mixin(LevelChunk.class)
abstract class LevelChunkCubeLoadingMixin {

	@Inject(method = "runPostLoad()V", at = @At("TAIL"))
	private void deepworld$attachCubeLoading(CallbackInfo ci) {
		LevelChunk self = (LevelChunk) (Object) this;
		if (self.getLevel() instanceof ServerLevel level) {
			CubeLoading loading = CubeQueries.loading(level);
			if (loading != null) {
				loading.attach(self);
			}
		}
	}

	/**
	 * Everything-cubic step 18: entities are loaded per cube, so a block entity ticks where its cube has its entities, not
	 * where every visible cube of its column has them. Target: the {@code ServerLevel#areEntitiesLoaded} call in
	 * {@code LevelChunk#isTicking(BlockPos)}, asked for each ticking block entity every tick. Server thread.
	 */
	@WrapOperation(method = "isTicking(Lnet/minecraft/core/BlockPos;)Z",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;areEntitiesLoaded(J)Z"))
	private boolean deepworld$cubeEntitiesLoaded(ServerLevel level, long chunkKey, Operation<Boolean> original, BlockPos pos) {
		return CubeQueries.cubeEntitiesLoaded(level, pos.getX(), pos.getY(), pos.getZ(), () -> original.call(level, chunkKey));
	}
}
