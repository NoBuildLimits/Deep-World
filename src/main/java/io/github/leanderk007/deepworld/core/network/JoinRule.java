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
 * DeepWorld with the server's {@link #PROTOCOL}. The mod's version does not matter: every version
 * with the same protocol joins every other, older or newer.
 *
 * <p>Loader-independent: no Minecraft or loader classes. Pure functions, any thread.
 */
public final class JoinRule {

	/**
	 * The one number that decides whether two DeepWorlds can play together. It stays the same from
	 * version to version. Raise it by one only when a client and a server on either side of a change
	 * would misunderstand each other: when one of DeepWorld's packets, or one of the game's as
	 * {@code patches/} changes them, is written or read differently.
	 */
	public static final int PROTOCOL = 1;

	private JoinRule() {
	}

	/** Where DeepWorld can be downloaded. */
	public static final String PAGE = "https://github.com/NoBuildLimits/Deep-World";

	/** Why a client without DeepWorld is refused, beside a button that opens {@link #PAGE}. */
	public static String missingDeepWorld(String serverVersion) {
		return "This server runs DeepWorld " + serverVersion + ". Install DeepWorld " + serverVersion + " to join.";
	}

	/** The same where there is no button: with {@link #PAGE} as text. */
	public static String withoutDeepWorld(String serverVersion) {
		return missingDeepWorld(serverVersion) + "\n" + PAGE;
	}

	/**
	 * Why a client with DeepWorld {@code clientVersion}, which speaks {@code clientProtocol}, is refused by a
	 * server running {@code serverVersion} with {@code serverProtocol}, or empty if it may join (the protocols
	 * are the same). The versions are only for the message.
	 */
	public static Optional<String> refusal(int serverProtocol, String serverVersion, int clientProtocol, String clientVersion) {
		if (serverProtocol == clientProtocol) {
			return Optional.empty();
		}
		return Optional.of("This server runs DeepWorld " + serverVersion + ", which cannot play together with your DeepWorld "
				+ clientVersion + ". Install DeepWorld " + serverVersion + " to join.");
	}
}
