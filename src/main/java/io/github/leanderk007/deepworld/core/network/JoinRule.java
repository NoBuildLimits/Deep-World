/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.core.network;

import java.util.Optional;

/**
 * Which clients a DeepWorld server lets join, and what it tells the others: a client must have
 * DeepWorld, and exactly the server's version of it. Nothing is negotiated: the network protocol
 * may change from one version to the next, so a client of any other version is refused.
 *
 * <p>Loader-independent: no Minecraft or loader classes. Pure functions, any thread.
 */
public final class JoinRule {

	private JoinRule() {
	}

	/** Why a client without DeepWorld is refused. */
	public static String withoutDeepWorld(String serverVersion) {
		return "This server runs DeepWorld " + serverVersion + ". Install DeepWorld " + serverVersion + " to join.";
	}

	/**
	 * Why a client with DeepWorld {@code clientVersion} is refused by a server running
	 * {@code serverVersion}, or empty if it may join (the two are the same version).
	 */
	public static Optional<String> refusal(String serverVersion, String clientVersion) {
		if (serverVersion.equals(clientVersion)) {
			return Optional.empty();
		}
		return Optional.of("This server runs DeepWorld " + serverVersion + ", but you have DeepWorld " + clientVersion
				+ ". Install DeepWorld " + serverVersion + " to join.");
	}
}
