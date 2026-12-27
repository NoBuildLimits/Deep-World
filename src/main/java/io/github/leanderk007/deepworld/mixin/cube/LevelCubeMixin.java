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

import com.llamalad7.mixinextras.injector.ModifyReturnValue;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;

import io.github.leanderk007.deepworld.vanilla.cube.CubeQueries;
import io.github.leanderk007.deepworld.vanilla.cube.CubeTickets;

/**
 * Loaded-ness and block ticking stop at the cube's edge (Goal 3 step 8c, "Unloaded cube").
 *
 * <p>Targets: {@code Level#isLoaded(BlockPos)} and {@code Level#shouldTickBlocksAt(BlockPos)}, and
 * {@code LevelReader#hasChunksAt} with a Y range, overridden here for every level. Reason: vanilla
 * answers per column; a server level now answers per cube ({@link CubeQueries}). Client levels, and
 * positions outside the extent, answer as vanilla. Server thread only.
 */
@Mixin(Level.class)
abstract class LevelCubeMixin {

	@ModifyReturnValue(method = "isLoaded(Lnet/minecraft/core/BlockPos;)Z", at = @At("RETURN"))
	private boolean deepworld$cubeLoaded(boolean loaded, BlockPos pos) {
		return loaded && (!((Object) this instanceof ServerLevel level)
				|| CubeQueries.loaded(level, pos.getX(), pos.getY(), pos.getZ(), CubeTickets.FULL));
	}

	@Inject(method = "shouldTickBlocksAt(Lnet/minecraft/core/BlockPos;)Z", at = @At("HEAD"), cancellable = true)
	private void deepworld$cubeTicksBlocks(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
		if ((Object) this instanceof ServerLevel level && CubeQueries.hasCube(level, pos.getY())) {
			cir.setReturnValue(level.getChunkSource().hasChunk(pos.getX() >> 4, pos.getZ() >> 4)
					&& CubeQueries.simulates(level, pos.getX(), pos.getY(), pos.getZ(), CubeTickets.BLOCK_TICKING));
		}
	}

	/**
	 * Vanilla's {@code LevelReader#hasChunksAt} with a Y range (columns loaded, the range inside the
	 * level), and on a server level every cube of the box loaded. Overrides {@code hasChunksAt(JJJJJJ)Z}: the
	 * signature must stay the game's (Goal 5: longs), or this is only added and never called.
	 */
	public boolean hasChunksAt(long x0, long y0, long z0, long x1, long y1, long z1) {
		Level self = (Level) (Object) this;
		if (y1 < self.getMinY() || y0 > self.getMaxY() || !self.hasChunksAt(x0, z0, x1, z1)) {
			return false;
		}
		return !(self instanceof ServerLevel level) || CubeQueries.allLoaded(level, x0, y0, z0, x1, y1, z1);
	}
}
