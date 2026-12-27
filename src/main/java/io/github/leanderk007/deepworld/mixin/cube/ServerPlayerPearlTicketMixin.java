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
import com.llamalad7.mixinextras.sugar.Local;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import net.minecraft.world.level.ChunkPos;

import io.github.leanderk007.deepworld.vanilla.cube.CubeQueries;

/**
 * An ender pearl's ticket has a Y (Goal 3 step 8c, "Tickets").
 *
 * <p>Targets: {@code ServerPlayer#registerAndUpdateEnderPearlTicket} (a pearl in flight, placed
 * again as its ticket runs out) and the call of {@code placeEnderPearlTicket} in
 * {@code loadAndSpawnEnderPearl} (a player's pearls coming back with the player). Reason: vanilla's
 * pearl ticket is a column's (it stays for memory); the same ticket at the pearl's cube gives the
 * levels. Server thread.
 */
@Mixin(ServerPlayer.class)
abstract class ServerPlayerPearlTicketMixin {

	@Inject(method = "registerAndUpdateEnderPearlTicket(Lnet/minecraft/world/entity/projectile/throwableitemprojectile/ThrownEnderpearl;)J", at = @At("HEAD"))
	private void deepworld$cubePearlTicket(ThrownEnderpearl enderpearl, CallbackInfoReturnable<Long> cir) {
		if (enderpearl.level() instanceof ServerLevel level) {
			CubeQueries.tickets(level).placeEnderPearlTicket(enderpearl.blockPosition());
		}
	}

	@WrapOperation(method = "loadAndSpawnEnderPearl(Lnet/minecraft/world/level/storage/ValueInput;)V", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/server/level/ServerPlayer;placeEnderPearlTicket(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/ChunkPos;)J"))
	private long deepworld$cubePearlTicketOnLoad(ServerLevel level, ChunkPos chunk, Operation<Long> original, @Local Entity pearl) {
		CubeQueries.tickets(level).placeEnderPearlTicket(pearl.blockPosition());
		return original.call(level, chunk);
	}
}
