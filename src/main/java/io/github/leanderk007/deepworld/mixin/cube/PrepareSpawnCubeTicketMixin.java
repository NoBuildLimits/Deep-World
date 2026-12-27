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

import java.util.concurrent.CompletableFuture;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;

import io.github.leanderk007.deepworld.vanilla.cube.SpawnTickets;

/**
 * A joining player's spawn ticket is a ticket at the cube the player appears in (everything-cubic step 23).
 *
 * <p>Target: in {@code PrepareSpawnTask$Preparing#tick}, just before the call of {@code ChunkLoadCounter#track}, which
 * places vanilla's PLAYER_SPAWN ticket (radius 3) on the spawn position's column. Reason: vanilla's ticket has no Y; the
 * cube it is for is named first ({@link SpawnTickets#addPlayerSpawnCube}), and it takes the ticket's level and goes with
 * it. {@code PrepareSpawnTask$Ready#keepAlive} places the ticket again ({@code PrepareSpawnReadyCubeTicketMixin}). Server thread.
 */
@Mixin(targets = "net.minecraft.server.network.config.PrepareSpawnTask$Preparing")
abstract class PrepareSpawnCubeTicketMixin {

	@Shadow
	@Final
	private ServerLevel spawnLevel;

	@Shadow
	@Final
	private CompletableFuture<Vec3> spawnPosition;

	@Inject(method = "tick()Lnet/minecraft/server/network/config/PrepareSpawnTask$Ready;", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/server/level/ChunkLoadCounter;track(Lnet/minecraft/server/level/ServerLevel;Ljava/lang/Runnable;)V"))
	private void deepworld$playerSpawnCube(CallbackInfoReturnable<?> cir) {
		// tick() reaches the call only once the position is known.
		SpawnTickets.addPlayerSpawnCube(this.spawnLevel, this.spawnPosition.join());
	}
}
