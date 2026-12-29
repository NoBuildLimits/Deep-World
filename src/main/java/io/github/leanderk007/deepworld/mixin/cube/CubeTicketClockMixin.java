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

import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.level.TicketStorage;

import io.github.leanderk007.deepworld.vanilla.cube.CubeTicketsOwner;

/**
 * Portal and ender pearl tickets with a Y run out as vanilla's do (Goal 3 step 8c).
 *
 * <p>Target: {@code TicketStorage#purgeStaleTickets}, called once a tick by {@code ServerChunkCache}.
 * Reason: it is where vanilla counts its tickets' time down. Server thread.
 */
@Mixin(TicketStorage.class)
abstract class CubeTicketClockMixin {

	@Inject(method = "purgeStaleTickets(Lnet/minecraft/server/level/ChunkMap;)V", at = @At("TAIL"))
	private void deepworld$tickCubeTickets(ChunkMap chunkMap, CallbackInfo ci) {
		((CubeTicketsOwner) chunkMap.getDistanceManager()).deepworld$cubeTickets().tick();
	}
}
