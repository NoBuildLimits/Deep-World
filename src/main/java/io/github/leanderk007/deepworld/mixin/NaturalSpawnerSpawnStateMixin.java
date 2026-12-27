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

import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.NaturalSpawner;

import io.github.leanderk007.deepworld.core.world.SpawnCap;

/**
 * The mob cap per cube (Goal 3, "Spawning"): category maximum × cubes within 8 of a player ÷ 4 913.
 *
 * <p>Target: {@code SpawnState#canSpawnForCategoryGlobal}, at HEAD, cancelled with the answer.
 * Reason: vanilla's cap is maximum × chunks within 8 of a player ÷ 289, and the state's
 * {@code spawnableChunkCount} now holds the cube count ({@code ServerChunkCacheMixin}), so only the
 * divisor and the arithmetic change; vanilla's comparison (current count below the cap) is kept.
 * Server thread, as vanilla's spawning.
 */
@Mixin(NaturalSpawner.SpawnState.class)
public abstract class NaturalSpawnerSpawnStateMixin {

	@Shadow
	@Final
	private int spawnableChunkCount;

	@Shadow
	@Final
	private Object2IntOpenHashMap<MobCategory> mobCategoryCounts;

	@Inject(method = "canSpawnForCategoryGlobal(Lnet/minecraft/world/entity/MobCategory;)Z", at = @At("HEAD"), cancellable = true)
	private void deepworld$capPerCube(MobCategory category, CallbackInfoReturnable<Boolean> cir) {
		cir.setReturnValue(this.mobCategoryCounts.getInt(category) < SpawnCap.cap(category.getMaxInstancesPerChunk(), this.spawnableChunkCount));
	}
}
