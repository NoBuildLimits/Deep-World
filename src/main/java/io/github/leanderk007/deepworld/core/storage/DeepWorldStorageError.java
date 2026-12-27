/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.core.storage;

/**
 * A DeepWorld read, decode, splice or write failure.
 *
 * <p>This is deliberately an {@link Error}, not an {@code IOException}: in
 * vanilla's {@code ChunkMap#handleChunkLoadFailure} only an {@code Error}
 * reaches the crash branch; every other throwable ends in an empty chunk being
 * created, which would then be saved over the stored data. Failing loudly is
 * the only safe outcome for a storage failure.
 *
 * <p>Plain Java, no Minecraft or loader dependency.
 */
public final class DeepWorldStorageError extends Error {

	private static final long serialVersionUID = 1L;

	public DeepWorldStorageError(String message) {
		super(message);
	}

	public DeepWorldStorageError(String message, Throwable cause) {
		super(message, cause);
	}
}
