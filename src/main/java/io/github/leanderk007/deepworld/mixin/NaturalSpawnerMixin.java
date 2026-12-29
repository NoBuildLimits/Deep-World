/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.chunk.ChunkAccess;

import io.github.leanderk007.deepworld.vanilla.OpenSky;
import io.github.leanderk007.deepworld.vanilla.SpawnCubes;

/**
 * Natural spawning attempts land per cube (Goal 3, "Spawning"; everything-cubic step 24, Q7).
 *
 * <p>Target: the {@code spawnCategoryForPosition} call in {@code spawnCategoryForChunk}, which the
 * patched method makes once per cube in memory of the column, after drawing a position with Y
 * inside that cube. Reason: the attempt goes ahead only if the cube ticks with entities and lies
 * within 8 cubes of a player, so no height or band limits where mobs spawn, and only if it is not in the
 * open sky, where it could not succeed ({@link OpenSky}). The original is called
 * whenever the attempt goes ahead. Server thread, as vanilla's spawning.
 */
@Mixin(NaturalSpawner.class)
public abstract class NaturalSpawnerMixin {

	@WrapOperation(
			method = "spawnCategoryForChunk(Lnet/minecraft/world/entity/MobCategory;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/chunk/LevelChunk;Lnet/minecraft/world/level/NaturalSpawner$SpawnPredicate;Lnet/minecraft/world/level/NaturalSpawner$AfterSpawnCallback;)V",
			at = @At(
					value = "INVOKE",
					target = "Lnet/minecraft/world/level/NaturalSpawner;spawnCategoryForPosition(Lnet/minecraft/world/entity/MobCategory;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/NaturalSpawner$SpawnPredicate;Lnet/minecraft/world/level/NaturalSpawner$AfterSpawnCallback;)V"))
	private static void deepworld$onlyInCubesNearAPlayer(MobCategory category, ServerLevel level, ChunkAccess chunk, BlockPos start,
			NaturalSpawner.SpawnPredicate extraTest, NaturalSpawner.AfterSpawnCallback spawnCallback, Operation<Void> original) {
		if (!OpenSky.nothingSpawns(level, start) && SpawnCubes.spawnsIn(level, start)) {
			original.call(category, level, chunk, start, extraTest, spawnCallback);
		}
	}
}
