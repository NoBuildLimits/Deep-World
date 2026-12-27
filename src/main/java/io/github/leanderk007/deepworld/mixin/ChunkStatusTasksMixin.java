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

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.StaticCache2D;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.status.ChunkStatusTasks;
import net.minecraft.world.level.chunk.status.ChunkStep;
import net.minecraft.world.level.chunk.status.WorldGenContext;

import io.github.leanderk007.deepworld.vanilla.GenerationJob;
import io.github.leanderk007.deepworld.vanilla.GenerationStore;

/**
 * A chunk holder's generation as jobs (everything-cubic step 13, Q1). The patched {@code ChunkPyramid#GENERATION_PYRAMID}
 * runs only these three steps of its own (the others pass through): structure starts and references from the 2D store,
 * and the generation job. None needs a neighbouring holder. Each runs on a chunk generation thread, off the main thread;
 * see {@link GenerationStore} and {@link GenerationJob} for their threads.
 */
@Mixin(ChunkStatusTasks.class)
public abstract class ChunkStatusTasksMixin {

	/**
	 * Target: the whole of {@code generateStructureStarts}. Reason: an X/Z's structure starts are 2D data (Q3), read from
	 * the 2D store or worked out from the seed and stored there, so that a generation job finds them for the X/Zs around
	 * it without a holder there. Vanilla's own work is what {@link GenerationStore} does when none are stored.
	 */
	@Inject(method = "generateStructureStarts(Lnet/minecraft/world/level/chunk/status/WorldGenContext;Lnet/minecraft/world/level/chunk/status/ChunkStep;Lnet/minecraft/util/StaticCache2D;Lnet/minecraft/world/level/chunk/ChunkAccess;)Ljava/util/concurrent/CompletableFuture;", at = @At("HEAD"), cancellable = true)
	private static void deepworld$startsFromThe2DStore(WorldGenContext context, ChunkStep step, StaticCache2D<GenerationChunkHolder> chunks,
			ChunkAccess chunk, CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
		ServerLevel level = context.level();
		chunk.setAllStarts(GenerationStore.of(level).starts(chunk.getPos()));
		level.onStructureStartsAvailable(chunk);
		cir.setReturnValue(CompletableFuture.completedFuture(chunk));
	}

	/**
	 * Target: the whole of {@code generateStructureReferences}. Reason: as {@link #deepworld$startsFromThe2DStore}, for
	 * the references, which vanilla works out from the starts within 8 through holders there; the 2D store has them.
	 */
	@Inject(method = "generateStructureReferences(Lnet/minecraft/world/level/chunk/status/WorldGenContext;Lnet/minecraft/world/level/chunk/status/ChunkStep;Lnet/minecraft/util/StaticCache2D;Lnet/minecraft/world/level/chunk/ChunkAccess;)Ljava/util/concurrent/CompletableFuture;", at = @At("HEAD"), cancellable = true)
	private static void deepworld$referencesFromThe2DStore(WorldGenContext context, ChunkStep step, StaticCache2D<GenerationChunkHolder> chunks,
			ChunkAccess chunk, CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
		chunk.setAllReferences(GenerationStore.of(context.level()).references(chunk.getPos()));
		cir.setReturnValue(CompletableFuture.completedFuture(chunk));
	}

	/**
	 * Target: the whole of {@code generateByJob}, DeepWorld's own step (patched {@code ChunkStatusTasks}). Reason: it is
	 * where a chunk holder's chunk is generated: by its X/Z's job, which hands back the chunk to light
	 * ({@link GenerationJob#generate}). A chunk lit already (never expected here) only gets vanilla's light step.
	 */
	@Inject(method = "generateByJob(Lnet/minecraft/world/level/chunk/status/WorldGenContext;Lnet/minecraft/world/level/chunk/status/ChunkStep;Lnet/minecraft/util/StaticCache2D;Lnet/minecraft/world/level/chunk/ChunkAccess;)Ljava/util/concurrent/CompletableFuture;", at = @At("HEAD"), cancellable = true)
	private static void deepworld$runTheJob(WorldGenContext context, ChunkStep step, StaticCache2D<GenerationChunkHolder> chunks,
			ChunkAccess chunk, CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
		if (chunk.getPersistedStatus().isBefore(ChunkStatus.LIGHT)) {
			cir.setReturnValue(GenerationJob.generate(context, step, chunks, chunk.getPos()));
		}
	}
}
