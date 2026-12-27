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

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;

import io.github.leanderk007.deepworld.core.world.VerticalExtent;
import io.github.leanderk007.deepworld.vanilla.cube.CubeLoading;
import io.github.leanderk007.deepworld.vanilla.cube.CubeTicketsOwner;

/**
 * Hands the dimension's extent to its tickets with a Y (Goal 3 step 8c) and gives it its cube
 * loading (step 8d).
 *
 * <p>Target: the end of {@code ChunkMap}'s constructor, the first point where both the level and
 * its {@code DistanceManager} exist, before any player. Server thread.
 */
@Mixin(ChunkMap.class)
abstract class ChunkMapCubeMixin {

	@Shadow
	@Final
	private ServerLevel level;

	@Shadow
	@Final
	private it.unimi.dsi.fastutil.longs.LongSet chunksToEagerlySave;

	@Shadow
	public abstract net.minecraft.server.level.DistanceManager getDistanceManager();

	@Inject(method = "<init>(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess;"
			+ "Lcom/mojang/datafixers/DataFixer;Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplateManager;"
			+ "Ljava/util/concurrent/Executor;Lnet/minecraft/util/thread/BlockableEventLoop;Lnet/minecraft/world/level/chunk/LightChunkGetter;"
			+ "Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/world/level/entity/ChunkStatusUpdateListener;"
			+ "Lnet/minecraft/world/level/TicketStorage;IZ)V", at = @At("TAIL"))
	private void deepworld$extentForCubeTickets(CallbackInfo ci) {
		VerticalExtent extent = VerticalExtent.ofSections(this.level.getMinSectionY(), this.level.getMaxSectionY());
		CubeTicketsOwner owner = (CubeTicketsOwner) getDistanceManager();
		owner.deepworld$setShape(extent);
		it.unimi.dsi.fastutil.longs.LongSet eagerly = this.chunksToEagerlySave;
		owner.deepworld$setCubeLoading(new CubeLoading(this.level, eagerly::add));
	}

	/**
	 * Target: the head of {@code resendBiomesForChunks} ({@code /fillbiome}), cancelled: vanilla's biome packet is per
	 * column, so each cube in memory of the chunks goes instead, with its biomes, to the players who see it (everything-cubic
	 * step 19, Q8). Server thread.
	 */
	@Inject(method = "resendBiomesForChunks(Ljava/util/List;)V", at = @At("HEAD"), cancellable = true)
	private void deepworld$resendBiomesPerCube(java.util.List<net.minecraft.world.level.chunk.ChunkAccess> chunks, CallbackInfo ci) {
		io.github.leanderk007.deepworld.vanilla.cube.CubeSync.resendBiomes(this.level, chunks);
		ci.cancel();
	}
}
