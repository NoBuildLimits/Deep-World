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

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;

import io.github.leanderk007.deepworld.vanilla.cube.SpawnTickets;

/**
 * A joining player's spawn ticket, placed again while the player is ready to join, stays at the player's cube
 * (everything-cubic step 23; the first placing is {@code PrepareSpawnCubeTicketMixin}'s).
 *
 * <p>Target: the head of {@code PrepareSpawnTask$Ready#keepAlive}, which places vanilla's PLAYER_SPAWN ticket (radius 3)
 * on the spawn position's column again. Reason: vanilla's ticket has no Y; the cube is named again
 * ({@link SpawnTickets#addPlayerSpawnCube}) in case the ticket ran out in between, and keeps the ticket's level while its
 * column has one. Server thread.
 */
@Mixin(targets = "net.minecraft.server.network.config.PrepareSpawnTask$Ready")
abstract class PrepareSpawnReadyCubeTicketMixin {

	@Shadow
	@Final
	private ServerLevel spawnLevel;

	@Shadow
	@Final
	private Vec3 spawnPosition;

	@Inject(method = "keepAlive()V", at = @At("HEAD"))
	private void deepworld$keepPlayerSpawnCube(CallbackInfo ci) {
		SpawnTickets.addPlayerSpawnCube(this.spawnLevel, this.spawnPosition);
	}
}
