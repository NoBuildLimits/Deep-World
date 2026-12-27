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

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.TicketStorage;

import io.github.leanderk007.deepworld.core.world.ActiveSettings;
import io.github.leanderk007.deepworld.core.world.WorldSettings;
import io.github.leanderk007.deepworld.vanilla.cube.CubeTickets;
import io.github.leanderk007.deepworld.vanilla.cube.CubeTicketsOwner;

/**
 * Portal and ender pearl tickets with a Y run out as vanilla's do (Goal 3 step 8c), and the cube tickets hear how far up
 * and down things run around each player (world settings).
 *
 * <p>Target: {@code TicketStorage#purgeStaleTickets}, called once a tick by {@code ServerChunkCache}.
 * Reason: it is where vanilla counts its tickets' time down. Server thread.
 */
@Mixin(TicketStorage.class)
abstract class CubeTicketClockMixin {

	@Inject(method = "purgeStaleTickets(Lnet/minecraft/server/level/ChunkMap;)V", at = @At("TAIL"))
	private void deepworld$tickCubeTickets(ChunkMap chunkMap, CallbackInfo ci) {
		CubeTicketsOwner owner = (CubeTicketsOwner) chunkMap.getDistanceManager();
		CubeTickets tickets = owner.deepworld$cubeTickets();
		tickets.tick();
		// World settings: how far up and down things run around each player, as far as that player sees unless the world says.
		Long2IntOpenHashMap vertical = new Long2IntOpenHashMap();
		WorldSettings settings = ActiveSettings.server();
		for (ServerPlayer player : owner.deepworld$cubeLoading().level().players()) {
			int renderDistance = Mth.clamp(player.requestedViewDistance(), 2, Math.max(2, tickets.viewDistance()));
			long cube = tickets.cubeOf(player.getLastSectionPos().asLong());
			vertical.put(cube, Math.max(vertical.get(cube), settings.verticalSimulation(renderDistance)));
		}
		tickets.setVerticalSimulation(vertical);
	}
}
