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

import io.github.leanderk007.deepworld.core.world.VerticalExtent;

/**
 * A dimension's {@code DistanceManager} with DeepWorld's cube levels (mixed in by
 * {@code mixin.cube.DistanceManagerMixin}). Server thread only.
 */
public interface CubeTicketsOwner {

	/** The dimension's tickets and their cube levels. */
	CubeTickets deepworld$cubeTickets();

	/** Sets the dimension's extent, once, before the first ticket with a Y ({@code ChunkMap}'s constructor). */
	void deepworld$setShape(VerticalExtent extent);

	/** The dimension's cube loading, or {@code null} before {@code ChunkMap}'s constructor has set it. */
	CubeLoading deepworld$cubeLoading();

	/** Sets the dimension's cube loading, once ({@code ChunkMap}'s constructor). */
	void deepworld$setCubeLoading(CubeLoading loading);
}
