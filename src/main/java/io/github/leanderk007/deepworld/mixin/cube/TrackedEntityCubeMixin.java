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

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

/**
 * Entity tracking follows the player's 3D view of cubes (everything-cubic step 19, Q8): a player is sent an entity only
 * while they see the cube it is in, not only its X/Z. Otherwise the client would hold entities in cubes it does not hold.
 *
 * <p>Target: in {@code ChunkMap$TrackedEntity#updatePlayer}, vanilla's check that the player tracks the entity's X/Z
 * ({@code ChunkMap#isChunkTracked}); the cube's Y is checked with it. Vanilla calls {@code updatePlayer} whenever the
 * player moves and whenever the entity enters another section, Y included, so a vertical move of either is seen.
 * Server thread.
 */
@Mixin(targets = "net.minecraft.server.level.ChunkMap$TrackedEntity")
abstract class TrackedEntityCubeMixin {

	@Shadow
	@Final
	private Entity entity;

	@WrapOperation(method = "updatePlayer(Lnet/minecraft/server/level/ServerPlayer;)V", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/server/level/ChunkMap;isChunkTracked(Lnet/minecraft/server/level/ServerPlayer;JJ)Z"))
	private boolean deepworld$tracksTheEntitysCube(ChunkMap chunkMap, ServerPlayer player, long chunkX, long chunkZ, Operation<Boolean> original) {
		return original.call(chunkMap, player, chunkX, chunkZ)
				&& ChunkHolder.seesCube(player, chunkX, SectionPos.blockToSectionCoord(this.entity.getBlockY()), chunkZ);
	}
}
