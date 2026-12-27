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
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;

import io.github.leanderk007.deepworld.vanilla.cube.CubeQueries;

/**
 * A portal's ticket has a Y (Goal 3 step 8c, "Tickets").
 *
 * <p>Target: {@code Entity#placePortalTicket}. Reason: vanilla's portal ticket is a column's; it
 * stays for memory, and the same ticket at the portal's cube gives the levels. Server thread.
 */
@Mixin(Entity.class)
abstract class EntityPortalTicketMixin {

	@Inject(method = "placePortalTicket(Lnet/minecraft/core/BlockPos;)V", at = @At("HEAD"))
	private void deepworld$cubePortalTicket(BlockPos ticketPosition, CallbackInfo ci) {
		if (((Entity) (Object) this).level() instanceof ServerLevel level) {
			CubeQueries.tickets(level).placePortalTicket(ticketPosition);
		}
	}
}
