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

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.server.level.ChunkHolder;
import net.minecraft.world.level.chunk.LevelChunk;

import io.github.leanderk007.deepworld.vanilla.cube.CubeSync;

/**
 * Sends changed light cube by cube (Step 1.6).
 *
 * <p>Target: the head of {@code ChunkHolder#broadcastChanges}, where vanilla sent the column's changed
 * light sections in one packet with a bit per section of the level's range; the patched method only
 * clears what is left of them. Server thread.
 */
@Mixin(ChunkHolder.class)
abstract class ChunkHolderCubeMixin {

	@Inject(method = "broadcastChanges(Lnet/minecraft/world/level/chunk/LevelChunk;)V", at = @At("HEAD"))
	private void deepworld$lightPerCube(LevelChunk chunk, CallbackInfo ci) {
		CubeSync.broadcastLight((ChunkHolder) (Object) this, chunk);
	}
}
