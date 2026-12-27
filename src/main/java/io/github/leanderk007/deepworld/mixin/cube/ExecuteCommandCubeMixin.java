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

import net.minecraft.core.BlockPos;
import net.minecraft.server.commands.ExecuteCommand;
import net.minecraft.server.level.ServerLevel;

import io.github.leanderk007.deepworld.vanilla.cube.CubeQueries;
import io.github.leanderk007.deepworld.vanilla.cube.CubeTickets;

/**
 * {@code /execute if loaded} asks about the cube (Goal 3 step 8c).
 *
 * <p>Target: {@code ExecuteCommand#isChunkLoaded}: the column is entity ticking and its entities are
 * loaded. Reason: it knows no Y; the cube must now be entity ticking too, by its own level (everything-cubic
 * step 17). Server thread.
 */
@Mixin(ExecuteCommand.class)
abstract class ExecuteCommandCubeMixin {

	@ModifyReturnValue(method = "isChunkLoaded(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;)Z", at = @At("RETURN"))
	private static boolean deepworld$cubeLoaded(boolean loaded, ServerLevel level, BlockPos pos) {
		return loaded && CubeQueries.loaded(level, pos.getX(), pos.getY(), pos.getZ(), CubeTickets.ENTITY_TICKING);
	}
}
