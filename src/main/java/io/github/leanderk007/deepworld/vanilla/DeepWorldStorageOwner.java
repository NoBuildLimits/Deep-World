/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.vanilla;

import io.github.leanderk007.deepworld.core.storage.DeepWorldStorage;

/**
 * Implemented on {@code ChunkMap} by {@code ChunkMapMixin}: lets other mixins reach the DeepWorld
 * storage (and generation store) a {@code ChunkMap} owns by casting the {@code ChunkMap} to this interface.
 *
 * <p>It must not live in the mixin package: Mixin refuses to load an ordinary class from a
 * package it owns.
 */
public interface DeepWorldStorageOwner {

	/** The storage of this dimension, or {@code null} before it is opened. */
	DeepWorldStorage deepworld$storage();

	/** What the generation jobs of this dimension share (everything-cubic step 13), or {@code null} before the storage is opened. */
	GenerationStore deepworld$generationStore();
}
