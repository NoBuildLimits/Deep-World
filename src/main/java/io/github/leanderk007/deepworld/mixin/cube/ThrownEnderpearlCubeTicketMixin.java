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
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;

/**
 * An ender pearl's ticket follows it from cube to cube (Goal 3 step 8c, "Tickets").
 *
 * <p>Target: the end of {@code ThrownEnderpearl#tick}. Reason: vanilla renews the pearl's ticket when its chunk's X
 * or Z changes; its ticket now has a Y ({@code ServerPlayerPearlTicketMixin}), so a pearl falling into the next cube
 * would stop ticking there and hang. The ticket is renewed, as vanilla renews it, when the section Y changes. Server
 * thread.
 */
@Mixin(ThrownEnderpearl.class)
abstract class ThrownEnderpearlCubeTicketMixin {

	@Shadow
	private long ticketTimer;

	/** The section Y the ticket was last placed for; {@code Long.MIN_VALUE} until the first tick. */
	@Unique
	private long deepworld$ticketSectionY = Long.MIN_VALUE;

	@Inject(method = "tick()V", at = @At("TAIL"))
	private void deepworld$followCube(CallbackInfo ci) {
		ThrownEnderpearl self = (ThrownEnderpearl) (Object) this;
		if (!(self.level() instanceof ServerLevel) || !self.isAlive()) {
			return;
		}
		long sectionY = SectionPos.blockToSectionCoord(self.getBlockY());
		long before = this.deepworld$ticketSectionY;
		this.deepworld$ticketSectionY = sectionY;
		// The first tick only notes the cube: vanilla places the first ticket itself.
		if (before != Long.MIN_VALUE && before != sectionY && self.getOwner() instanceof ServerPlayer owner) {
			this.ticketTimer = owner.registerAndUpdateEnderPearlTicket(self);
		}
	}
}
