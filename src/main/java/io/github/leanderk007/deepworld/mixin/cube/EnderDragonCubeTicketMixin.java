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

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;

import io.github.leanderk007.deepworld.vanilla.cube.BossTicket;

/**
 * The Ender Dragon acts as a player while a player is near it (everything-cubic step 22, decision 2, Q10; "near": a player
 * sees the fight's boss bar, so a dragon without a fight never does). The cubes around it stay loaded and ticking at
 * player distance; the arena has its own ticket ({@code EnderDragonFightCubeMixin}).
 *
 * <p>Target: the head of {@code EnderDragon#aiStep}, run every tick the dragon ticks. Reason: as the ender pearl's ticket
 * follows the pearl ({@code ThrownEnderpearlCubeTicketMixin}), the dragon's player-equivalent ticket follows it from cube
 * to cube, and goes as soon as no player sees the bar; it goes with the dragon as well ({@link BossTicket#register}).
 * Server thread.
 */
@Mixin(EnderDragon.class)
abstract class EnderDragonCubeTicketMixin implements BossTicket.Owner {

	@Unique
	private final BossTicket deepworld$bossTicket = new BossTicket();

	@Override
	public BossTicket deepworld$bossTicket() {
		return this.deepworld$bossTicket;
	}

	@Inject(method = "aiStep()V", at = @At("HEAD"))
	private void deepworld$followDragon(CallbackInfo ci) {
		EnderDragon self = (EnderDragon) (Object) this;
		if (self.level() instanceof ServerLevel level) {
			this.deepworld$bossTicket.follow(level, self.blockPosition(), !self.isRemoved() && BossTicket.bossBarSeen(self));
		}
	}
}
