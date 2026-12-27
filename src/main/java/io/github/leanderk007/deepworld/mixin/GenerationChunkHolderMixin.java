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

import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import net.minecraft.server.level.GenerationChunkHolder;

import io.github.leanderk007.deepworld.vanilla.GenerationJob;

/**
 * A generation step whose job the world's closing stopped ends as an unloaded chunk, unreported.
 *
 * <p>Target: the {@code CompletableFuture#handle} call in {@code applyStep}. Reason: vanilla reports every failed step as
 * a delayed crash, which would crash the next world; but the step must end, or its chunk holder's save never becomes
 * ready and shutdown waits for it to unload for ever ({@code ChunkMap#hasWork}). Every other result goes to vanilla's
 * handler. Runs on the thread that ends the job.
 */
@Mixin(GenerationChunkHolder.class)
abstract class GenerationChunkHolderMixin {

	@WrapOperation(
			method = "applyStep(Lnet/minecraft/world/level/chunk/status/ChunkStep;Lnet/minecraft/server/level/GeneratingChunkMap;Lnet/minecraft/util/StaticCache2D;)Ljava/util/concurrent/CompletableFuture;",
			at = @At(value = "INVOKE", target = "Ljava/util/concurrent/CompletableFuture;handle(Ljava/util/function/BiFunction;)Ljava/util/concurrent/CompletableFuture;"))
	private CompletableFuture<Object> deepworld$closingEndsQuietly(CompletableFuture<Object> step, BiFunction<Object, Throwable, Object> vanilla,
			Operation<CompletableFuture<Object>> original) {
		BiFunction<Object, Throwable, Object> handler = (chunk, error) -> error != null && GenerationJob.stoppedByClosing(error)
				? GenerationChunkHolder.UNLOADED_CHUNK
				: vanilla.apply(chunk, error);
		return original.call(step, handler);
	}
}
