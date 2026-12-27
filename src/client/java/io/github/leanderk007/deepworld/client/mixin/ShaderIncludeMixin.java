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

import com.mojang.renderpearl.api.pipeline.ShaderSource;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import com.llamalad7.mixinextras.sugar.Local;

import net.minecraft.resources.Identifier;

import io.github.leanderk007.deepworld.client.FogShader;

/**
 * The fog shader scales heights ({@link FogShader}).
 *
 * <p>Target: {@code ShaderSource.CachedIncludeSource#create}, through which every shader that others include goes.
 * Reason: to change the fog's as it is loaded instead of shipping a copy of the game's file. Any thread.
 */
@Mixin(ShaderSource.CachedIncludeSource.class)
abstract class ShaderIncludeMixin {

	@ModifyVariable(method = "create(Lnet/minecraft/resources/Identifier;Ljava/lang/String;)Lcom/mojang/renderpearl/api/pipeline/ShaderSource$CachedIncludeSource;",
			at = @At("HEAD"), argsOnly = true)
	private static String deepworld$scaleFogHeights(String source, @Local(argsOnly = true) Identifier id) {
		return id.getNamespace().equals("minecraft") && id.getPath().equals("fog.glsl") ? FogShader.scaleHeights(source) : source;
	}
}
