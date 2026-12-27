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
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.boss.wither.WitherBoss;

import io.github.leanderk007.deepworld.vanilla.cube.BossTicket;

/**
 * The Wither acts as a player while a player is near it (everything-cubic step 22, decision 2, Q10; "near": a player sees
 * its boss bar). The cubes around it stay loaded and ticking at player distance.
 *
 * <p>Targets: the head of {@code WitherBoss#aiStep}, run every tick the Wither ticks, and the tail of
 * {@code startSeenByPlayer} and {@code stopSeenByPlayer}, where vanilla shows and hides the bar. Reason: as the ender
 * pearl's ticket follows the pearl ({@code ThrownEnderpearlCubeTicketMixin}), the Wither's player-equivalent ticket
 * follows it from cube to cube; a Wither a player starts to see beyond the simulation distance does not tick yet, so it
 * gets its ticket when the bar is shown, and the last player gone, the ticket goes at once. It goes with the Wither as well
 * ({@link BossTicket#register}). Server thread.
 */
@Mixin(WitherBoss.class)
abstract class WitherBossCubeTicketMixin implements BossTicket.Owner, BossTicket.BossBar {

	@Shadow
	@Final
	private ServerBossEvent bossEvent;

	@Unique
	private final BossTicket deepworld$bossTicket = new BossTicket();

	@Override
	public BossTicket deepworld$bossTicket() {
		return this.deepworld$bossTicket;
	}

	@Override
	public boolean deepworld$bossBarSeen() {
		return !this.bossEvent.getPlayers().isEmpty();
	}

	@Inject(method = "aiStep()V", at = @At("HEAD"))
	private void deepworld$followWither(CallbackInfo ci) {
		deepworld$follow();
	}

	@Inject(method = "startSeenByPlayer(Lnet/minecraft/server/level/ServerPlayer;)V", at = @At("TAIL"))
	private void deepworld$seen(ServerPlayer player, CallbackInfo ci) {
		deepworld$follow();
	}

	@Inject(method = "stopSeenByPlayer(Lnet/minecraft/server/level/ServerPlayer;)V", at = @At("TAIL"))
	private void deepworld$unseen(ServerPlayer player, CallbackInfo ci) {
		deepworld$follow();
	}

	@Unique
	private void deepworld$follow() {
		WitherBoss self = (WitherBoss) (Object) this;
		if (self.level() instanceof ServerLevel level) {
			this.deepworld$bossTicket.follow(level, self.blockPosition(), !self.isRemoved() && deepworld$bossBarSeen());
		}
	}
}
