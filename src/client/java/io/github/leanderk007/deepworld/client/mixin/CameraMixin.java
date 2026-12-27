/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.client.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import net.minecraft.client.Camera;

import io.github.leanderk007.deepworld.core.world.ActiveSettings;

/**
 * The camera sees as far as the vertical view distance, where that is the farther (world settings).
 *
 * <p>Target: {@code Options#getEffectiveRenderDistance} in {@code Camera#update}, which the far plane is worked out
 * from. Reason: what lies beyond the far plane is cut off, up and down too.
 */
@Mixin(Camera.class)
abstract class CameraMixin {

	@ModifyExpressionValue(method = "update(Lnet/minecraft/client/DeltaTracker;)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Options;getEffectiveRenderDistance()I"))
	private int deepworld$verticalViewDistance(int renderDistance) {
		return Math.max(renderDistance, ActiveSettings.clientVerticalView(renderDistance));
	}
}
