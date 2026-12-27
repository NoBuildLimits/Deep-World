/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.vanilla.cube;

import java.util.function.ObjLongConsumer;

import net.minecraft.server.level.Ticket;

/**
 * Vanilla's {@code TicketStorage}, telling of every ticket it adds (mixed in by
 * {@code mixin.cube.TicketStorageCubeMixin}). Vanilla's own listeners hear of an added ticket only
 * if it is lower than the column's lowest so far. Server thread only.
 */
public interface CubeTicketStorage {

	/** Told of every ticket added to a column ({@code ChunkPos} long), whether or not it lowers the column's level; {@code null}: no one. */
	void deepworld$setTicketAddedListener(ObjLongConsumer<Ticket> listener);
}
