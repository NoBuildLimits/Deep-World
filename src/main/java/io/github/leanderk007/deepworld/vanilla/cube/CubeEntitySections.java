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

import net.minecraft.world.level.entity.Visibility;

/**
 * A server level whose entities are loaded, stored and made visible per cube (mixed in by
 * {@code mixin.cube.ServerLevelCubeMixin}; Goal 3 step 8f, everything-cubic step 18). Server thread.
 */
public interface CubeEntitySections {

	/** Cube {@code cubeKey} ({@code SectionPos#asLong}) has visibility {@code visibility} by its own tickets now. */
	void deepworld$updateCubeEntities(long cubeKey, Visibility visibility);

	/** Whether the entities of cube {@code cubeKey} ({@code SectionPos#asLong}) are loaded. */
	boolean deepworld$areCubeEntitiesLoaded(long cubeKey);
}
