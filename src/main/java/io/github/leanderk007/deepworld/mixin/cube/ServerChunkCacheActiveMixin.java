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

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerChunkCache;

import io.github.leanderk007.deepworld.vanilla.cube.CubeTicketsOwner;

/**
 * Players, portals and ender pearls keep their dimension active (Goal 3 step 8c).
 *
 * <p>Target: {@code ServerChunkCache#hasActiveTickets}, which {@code ServerLevel#tick} asks before
 * it stops ticking entities in an empty dimension. Reason: vanilla's player simulation ticket kept it
 * active and is no longer placed. Server thread.
 */
@Mixin(ServerChunkCache.class)
abstract class ServerChunkCacheActiveMixin {

	@Shadow
	@Final
	public ChunkMap chunkMap;

	@ModifyReturnValue(method = "hasActiveTickets()Z", at = @At("RETURN"))
	private boolean deepworld$cubeTicketsKeepActive(boolean active) {
		return active || ((CubeTicketsOwner) this.chunkMap.getDistanceManager()).deepworld$cubeTickets().keepsDimensionActive();
	}
}
