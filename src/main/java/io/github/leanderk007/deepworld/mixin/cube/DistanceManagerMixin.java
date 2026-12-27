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

import java.util.concurrent.Executor;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.LoadingChunkTracker;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.SimulationChunkTracker;
import net.minecraft.world.level.TicketStorage;

import io.github.leanderk007.deepworld.core.world.VerticalExtent;
import io.github.leanderk007.deepworld.vanilla.cube.CubeLoading;
import io.github.leanderk007.deepworld.vanilla.cube.CubeTicketStorage;
import io.github.leanderk007.deepworld.vanilla.cube.CubeTickets;
import io.github.leanderk007.deepworld.vanilla.cube.CubeTicketsOwner;

/**
 * Every cube has its own levels ({@link CubeTickets}, everything-cubic step 6).
 *
 * <p>Targets: {@code DistanceManager}'s constructor, {@code addPlayer}, {@code removePlayer},
 * {@code updatePlayerTickets}, {@code updateSimulationDistance} and {@code runAllUpdates}. Reason:
 * vanilla's tickets know no Y. A player is also a ticket at its cube in {@link CubeTickets}, as is a forced
 * cube (the ticket storage's cube forced listener, everything-cubic step 21), and every change to a
 * column's tickets is handed on to it (the ticket storage's listeners, wrapped, and
 * {@code mixin.cube.TicketStorageCubeMixin} for added tickets that do not lower the column), for the
 * cubes asked for with column tickets (spawn search, player spawn: everything-cubic step 23). Vanilla's
 * own tickets and column levels stay as they are: they are never above the lowest level of the
 * column's cubes and only keep the column alive; what is loaded or ticking is asked per cube.
 * Server thread only, as vanilla's.
 */
@Mixin(DistanceManager.class)
abstract class DistanceManagerMixin implements CubeTicketsOwner {

	@Shadow
	@Final
	private LoadingChunkTracker loadingChunkTracker;

	@Shadow
	@Final
	private SimulationChunkTracker simulationChunkTracker;

	@Unique
	private final CubeTickets deepworld$cubeTickets = new CubeTickets(null);

	@Unique
	private CubeLoading deepworld$cubeLoading;

	@Inject(method = "<init>(Lnet/minecraft/world/level/TicketStorage;Ljava/util/concurrent/Executor;Ljava/util/concurrent/Executor;)V", at = @At("TAIL"))
	private void deepworld$wireCubeTickets(TicketStorage storage, Executor executor, Executor mainThreadExecutor, CallbackInfo ci) {
		LoadingChunkTracker loading = this.loadingChunkTracker;
		SimulationChunkTracker simulation = this.simulationChunkTracker;
		CubeTickets cubeTickets = this.deepworld$cubeTickets;
		// The cubes asked for with column tickets (spawn search, player spawn: everything-cubic step 23) follow those tickets.
		storage.setLoadingChunkUpdatedListener((pos, level, onlyDecreased) -> {
			loading.update(pos, level, onlyDecreased);
			cubeTickets.columnTicketsChanged(pos);
		});
		storage.setSimulationChunkUpdatedListener((pos, level, onlyDecreased) -> {
			simulation.update(pos, level, onlyDecreased);
			cubeTickets.columnTicketsChanged(pos);
		});
		// The listeners above hear of an added ticket only if it lowers the column's level.
		((CubeTicketStorage) storage).deepworld$setTicketAddedListener((ticket, pos) -> cubeTickets.columnTicketsChanged(pos));
		// Forced cubes (/forceload, everything-cubic step 21) have their own ticket at their cube; their column's FORCED ticket only keeps the view.
		storage.setCubeForcedListener((x, y, z, forced) -> cubeTickets.setForced(SectionPos.asLong(x, y, z), forced));
		// Bosses' cube tickets (everything-cubic step 22) give their columns a DRAGON ticket, which keeps the 2D views alive.
		cubeTickets.setTicketStorage(storage);
	}

	@Override
	public CubeTickets deepworld$cubeTickets() {
		return this.deepworld$cubeTickets;
	}

	@Override
	public void deepworld$setShape(VerticalExtent extent) {
		this.deepworld$cubeTickets.setShape(extent);
	}

	@Override
	public CubeLoading deepworld$cubeLoading() {
		return this.deepworld$cubeLoading;
	}

	@Override
	public void deepworld$setCubeLoading(CubeLoading loading) {
		this.deepworld$cubeLoading = loading;
	}

	@Inject(method = "runAllUpdates(Lnet/minecraft/server/level/ChunkMap;)Z", at = @At("HEAD"))
	private void deepworld$runCubeUpdates(ChunkMap scheduler, CallbackInfoReturnable<Boolean> cir) {
		this.deepworld$cubeTickets.runAllUpdates();
		// Goal 3 step 8d: cubes that came into memory or left it (here, not in the queries' flush: it marks columns
		// unsaved and starts reads).
		CubeLoading loading = this.deepworld$cubeLoading;
		if (loading != null) {
			this.deepworld$cubeTickets.drainResidencyChanges(loading::residencyChanged);
		}
	}

	/**
	 * Goal 3 step 8f: the entity sections of columns whose cubes crossed a visibility level are worked out again. At
	 * every RETURN, after vanilla's own levels are up to date: the visibility is the lower of the column's and the cube's.
	 */
	@Inject(method = "runAllUpdates(Lnet/minecraft/server/level/ChunkMap;)Z", at = @At("RETURN"))
	private void deepworld$refreshEntityVisibility(ChunkMap scheduler, CallbackInfoReturnable<Boolean> cir) {
		CubeLoading loading = this.deepworld$cubeLoading;
		if (loading != null) {
			loading.refreshEntityVisibility(this.deepworld$cubeTickets);
		}
	}

	@Inject(method = "addPlayer(Lnet/minecraft/core/SectionPos;Lnet/minecraft/server/level/ServerPlayer;)V", at = @At("TAIL"))
	private void deepworld$addCubePlayer(SectionPos pos, ServerPlayer player, CallbackInfo ci) {
		this.deepworld$cubeTickets.addPlayer(pos.asLong());
	}

	@Inject(method = "removePlayer(Lnet/minecraft/core/SectionPos;Lnet/minecraft/server/level/ServerPlayer;)V", at = @At("TAIL"))
	private void deepworld$removeCubePlayer(SectionPos pos, ServerPlayer player, CallbackInfo ci) {
		this.deepworld$cubeTickets.removePlayer(pos.asLong());
	}

	@Inject(method = "updatePlayerTickets(I)V", at = @At("HEAD"))
	private void deepworld$cubeViewDistance(int viewDistance, CallbackInfo ci) {
		this.deepworld$cubeTickets.setViewDistance(viewDistance);
	}

	@Inject(method = "updateSimulationDistance(I)V", at = @At("HEAD"))
	private void deepworld$cubeSimulationDistance(int newDistance, CallbackInfo ci) {
		this.deepworld$cubeTickets.setSimulationDistance(newDistance);
	}
}
