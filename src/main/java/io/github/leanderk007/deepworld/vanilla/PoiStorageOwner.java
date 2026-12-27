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

import java.nio.file.Path;

import io.github.leanderk007.deepworld.core.storage.DeepWorldStorage;

/**
 * Implemented on vanilla's {@code SectionStorage} by {@code PoiStorageMixin}: lets
 * {@code ChunkMapMixin}, which knows the dimension folder, open the DeepWorld storage of the
 * points of interest of the {@code PoiManager} it has just created.
 *
 * <p>It must not live in the mixin package: Mixin refuses to load an ordinary class from a
 * package it owns.
 */
public interface PoiStorageOwner {

	/** Opens the storage. Called once, on the server thread, before the first read or write. */
	void deepworld$openPoiStorage(Path dimensionRoot);

	/** The storage, or {@code null} if it was never opened. */
	DeepWorldStorage deepworld$poiStorage();
}
