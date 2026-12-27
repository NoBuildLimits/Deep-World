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

/**
 * An entity storage that keeps bookkeeping per cube while the cube's entities are in memory (mixed in by
 * {@code mixin.EntityStorageMixin}; told by {@code mixin.cube.PersistentEntitySectionManagerCubeMixin}). Server thread.
 */
public interface CubeEntityStorage {

	/** The entities of cube {@code cubeKey} ({@code SectionPos#asLong}) were stored and have left memory. */
	void deepworld$cubeEntitiesUnloaded(long cubeKey);
}
