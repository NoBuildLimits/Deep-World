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

import java.util.Optional;
import java.util.function.Supplier;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.server.level.PlayerSpawnFinder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;

import io.github.leanderk007.deepworld.vanilla.cube.SpawnTickets;

/**
 * The spawn search loads the cubes at the candidate's surface, not its column's generated range (everything-cubic step 23,
 * decision 3).
 *
 * <p>Target: in {@code PlayerSpawnFinder#scheduleCandidate}, just before the call of {@code addTicketAndLoadWithRadius}
 * (vanilla's SPAWN_SEARCH ticket on the candidate's column). Reason: vanilla's ticket has no Y; the cubes it is for are
 * named first ({@link SpawnTickets#addSearchCubes}), and they take its level and go with it. Server thread.
 */
@Mixin(PlayerSpawnFinder.class)
abstract class PlayerSpawnFinderCubeTicketMixin {

	@Shadow
	@Final
	private ServerLevel level;

	@Inject(method = "scheduleCandidate(JJILjava/util/function/Supplier;)V", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/server/level/ServerChunkCache;addTicketAndLoadWithRadius(Lnet/minecraft/server/level/TicketType;"
					+ "Lnet/minecraft/world/level/ChunkPos;I)Ljava/util/concurrent/CompletableFuture;"))
	private void deepworld$spawnSearchCubes(long candidateX, long candidateZ, int candidateIndex, Supplier<Optional<Vec3>> candidateChecker,
			CallbackInfo ci) {
		SpawnTickets.addSearchCubes(this.level, candidateX, candidateZ);
	}
}
