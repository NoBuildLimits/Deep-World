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

import java.io.IOException;
import java.nio.file.Path;

import io.github.leanderk007.deepworld.DeepWorld;
import io.github.leanderk007.deepworld.core.storage.DeepWorldStorage;
import io.github.leanderk007.deepworld.core.storage.StoredData;

/**
 * Opens and closes the DeepWorld storages of a dimension for the mixins that own them: chunks
 * ({@code ChunkMapMixin}), entities ({@code EntityStorageMixin}) and points of interest
 * ({@code PoiStorageMixin}). One place, so that all three are logged and closed alike.
 *
 * <p>Called on the server thread while a level is created or closed.
 */
public final class DimensionStorages {

	private DimensionStorages() {
	}

	/** Opens the storage of one kind of data of a dimension, in the dimension's own folder. */
	public static DeepWorldStorage open(Path dimensionRoot, StoredData data) {
		DeepWorldStorage storage = new DeepWorldStorage(dimensionRoot, data);
		storage.setFailureListener(failure -> DeepWorld.LOGGER.error(
				"DeepWorld storage of the {} of '{}' failed. Every further save of {} in this dimension is refused, so"
						+ " that stored data is not overwritten. Quit, and restore the world from a copy if the"
						+ " problem persists.", data.label(), dimensionRoot, data.label(), failure));
		return storage;
	}

	/** Flushes and closes a storage; a failure is logged, never thrown, so that the rest of the shutdown goes on. */
	public static void close(DeepWorldStorage storage) {
		if (storage == null) {
			return;
		}
		try {
			storage.close();
		} catch (IOException | RuntimeException e) {
			DeepWorld.LOGGER.error("DeepWorld storage of the {} of '{}' could not be flushed on close; the last"
					+ " changes may be missing", storage.data().label(), storage.root(), e);
		}
	}
}
