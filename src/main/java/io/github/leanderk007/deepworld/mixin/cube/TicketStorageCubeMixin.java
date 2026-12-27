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

import java.util.function.ObjLongConsumer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.server.level.Ticket;
import net.minecraft.world.level.TicketStorage;

import io.github.leanderk007.deepworld.vanilla.cube.CubeTicketStorage;

/**
 * Every added column ticket is heard, so that the cubes asked for with it (spawn search, player spawn:
 * {@code CubeTickets#addColumnTicketCube}, everything-cubic step 23) take its level.
 *
 * <p>Target: {@code TicketStorage#addTicket(long, Ticket)} at RETURN, which every other way of adding a
 * ticket calls. Reason: vanilla tells its listeners of an added ticket only if it is lower than the
 * column's lowest so far; so a ticket that gives its cubes a level without lowering the column (a player
 * spawn ticket beside a player's loading ticket) went unheard. Server thread.
 */
@Mixin(TicketStorage.class)
abstract class TicketStorageCubeMixin implements CubeTicketStorage {

	@Unique
	private ObjLongConsumer<Ticket> deepworld$ticketAdded;

	@Override
	public void deepworld$setTicketAddedListener(ObjLongConsumer<Ticket> listener) {
		this.deepworld$ticketAdded = listener;
	}

	@Inject(method = "addTicket(JLnet/minecraft/server/level/Ticket;)Z", at = @At("RETURN"))
	private void deepworld$tellTicketAdded(long key, Ticket ticket, CallbackInfoReturnable<Boolean> cir) {
		ObjLongConsumer<Ticket> listener = this.deepworld$ticketAdded;
		// false: the same ticket was there already and only had its time reset.
		if (listener != null && cir.getReturnValue()) {
			listener.accept(ticket, key);
		}
	}
}
