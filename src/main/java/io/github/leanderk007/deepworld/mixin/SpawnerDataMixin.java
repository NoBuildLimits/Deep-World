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

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.util.valueproviders.IntProvider;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.biome.MobSpawnSettings;

import io.github.leanderk007.deepworld.vanilla.OpenSky;

/**
 * Notes every mob that a list of natural spawns names ({@link OpenSky}).
 *
 * <p>Target: the end of the constructor of {@code MobSpawnSettings.SpawnerData}. Reason: every entry of every such list is
 * one, whether from a biome, a structure, a data pack or another mod. Any thread.
 */
@Mixin(MobSpawnSettings.SpawnerData.class)
public abstract class SpawnerDataMixin {

	@Inject(method = "<init>(Lnet/minecraft/world/entity/EntityType;Lnet/minecraft/util/valueproviders/IntProvider;)V", at = @At("TAIL"))
	private void deepworld$noteMob(EntityType<?> type, IntProvider count, CallbackInfo ci) {
		OpenSky.LISTED.add(((MobSpawnSettings.SpawnerData) (Object) this).type());
	}
}
