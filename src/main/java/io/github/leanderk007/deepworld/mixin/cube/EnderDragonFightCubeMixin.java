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

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.dimension.end.EnderDragonFight;
import net.minecraft.world.level.levelgen.Heightmap;

import io.github.leanderk007.deepworld.vanilla.cube.BossTicket;
import io.github.leanderk007.deepworld.vanilla.cube.CubeQueries;
import io.github.leanderk007.deepworld.vanilla.cube.CubeTickets;

/**
 * The dragon fight's arena acts as a player while a player sees the boss bar (everything-cubic step 22, decision 2, Q10);
 * the dragon itself has its own ticket ({@code EnderDragonCubeTicketMixin}).
 *
 * <p>Targets: in {@code EnderDragonFight#tick}, the calls of {@code addTicketWithRadius} and {@code removeTicketWithRadius}
 * (vanilla's DRAGON ticket at column 0/0, radius 9), wrapped and not called; and the head of {@code isArenaLoaded},
 * cancelled. Reason: vanilla's ticket has no Y, so it loaded the arena's columns as boxes over their whole generated
 * range (about 20 000 cubes); now a player-equivalent ticket sits at the exit portal's cube, and the arena counts as
 * loaded once the 27 cubes around that cube block-tick with their entities loaded, where vanilla asked columns. Before
 * the exit portal is known, its cube is where vanilla would place it ({@code spawnExitPortal}: the surface at the podium).
 * Server thread.
 */
@Mixin(EnderDragonFight.class)
abstract class EnderDragonFightCubeMixin implements BossTicket.BossBar {

	@Shadow
	private ServerBossEvent dragonEvent;

	@Shadow
	private ServerLevel level;

	@Shadow
	private BlockPos origin;

	@Shadow
	private boolean skipArenaLoadedCheck;

	@Shadow
	private @Nullable BlockPos exitPortalLocation;

	@Unique
	private final BossTicket deepworld$arenaTicket = new BossTicket();

	@Override
	public boolean deepworld$bossBarSeen() {
		return !this.dragonEvent.getPlayers().isEmpty();
	}

	/** The exit portal, or, before it is known, where vanilla's {@code spawnExitPortal} would place it. */
	@Unique
	private BlockPos deepworld$arena() {
		if (this.exitPortalLocation != null) {
			return this.exitPortalLocation;
		}
		return this.level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, EnderDragonFight.getPodiumLocation(this.origin)).below();
	}

	@WrapOperation(method = "tick()V", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/server/level/ServerChunkCache;addTicketWithRadius(Lnet/minecraft/server/level/TicketType;Lnet/minecraft/world/level/ChunkPos;I)V"))
	private void deepworld$placeArenaTicket(ServerChunkCache cache, TicketType type, ChunkPos pos, int radius, Operation<Void> original) {
		this.deepworld$arenaTicket.follow(this.level, deepworld$arena(), true);
	}

	@WrapOperation(method = "tick()V", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/server/level/ServerChunkCache;removeTicketWithRadius(Lnet/minecraft/server/level/TicketType;Lnet/minecraft/world/level/ChunkPos;I)V"))
	private void deepworld$removeArenaTicket(ServerChunkCache cache, TicketType type, ChunkPos pos, int radius, Operation<Void> original) {
		this.deepworld$arenaTicket.release();
	}

	@Inject(method = "isArenaLoaded()Z", at = @At("HEAD"), cancellable = true)
	private void deepworld$cubeArenaLoaded(CallbackInfoReturnable<Boolean> cir) {
		if (this.skipArenaLoadedCheck) {
			return; // vanilla's own answer: true
		}
		BlockPos arena = deepworld$arena();
		for (int dx = -1; dx <= 1; dx++) {
			for (int dy = -1; dy <= 1; dy++) {
				for (int dz = -1; dz <= 1; dz++) {
					long x = arena.getX() + 16L * dx;
					long y = arena.getY() + 16L * dy;
					long z = arena.getZ() + 16L * dz;
					if (!CubeQueries.hasCube(this.level, y)) {
						continue;
					}
					// Vanilla asks for block-ticking columns (their loading level) and loaded entities; here each cube.
					if (!CubeQueries.loaded(this.level, x, y, z, CubeTickets.BLOCK_TICKING)
							|| !CubeQueries.cubeEntitiesLoaded(this.level, x, y, z, () -> false)) {
						cir.setReturnValue(false);
						return;
					}
				}
			}
		}
		cir.setReturnValue(true);
	}
}
