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

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;

import io.github.leanderk007.deepworld.core.world.ActiveSettings;
import io.github.leanderk007.deepworld.core.world.WorldSettings;

/**
 * The void hurts where the world's settings say (world settings, 10 December 2026): as in vanilla, 64 blocks below the
 * dimension's floor, unless the world says otherwise.
 *
 * <p>Target: {@code Level#getMinY} in {@code Entity#checkBelowWorld}, which hurts an entity 64 blocks below it. Reason:
 * in DeepWorld it is the bottom of the key's range, billions of blocks down. On the client it stays so: the server alone
 * knows the settings, and what the void removes it removes on the client too.
 */
@Mixin(Entity.class)
public abstract class EntityVoidMixin {

	@ModifyExpressionValue(method = "checkBelowWorld()V", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;getMinY()J"))
	private long deepworld$voidDepth(long minY) {
		if (!(((Entity) (Object) this).level() instanceof ServerLevel level)) {
			return minY;
		}
		long voidBelow = ActiveSettings.server().voidBelow(level.getGeneratedMinY());
		return voidBelow == Long.MIN_VALUE ? minY : voidBelow + WorldSettings.VANILLA_VOID_DEPTH;
	}
}
