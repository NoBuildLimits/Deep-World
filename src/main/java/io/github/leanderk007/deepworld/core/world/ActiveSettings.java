/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.core.world;

import java.util.Objects;

/**
 * The settings of the world that is open now, for code the settings cannot be handed to (the patched game). The
 * server's and the client's are apart, as both run in one game in singleplayer and the client may be on another server.
 *
 * <p>Any thread; a change is seen by all of them.
 */
public final class ActiveSettings {

	private static volatile WorldSettings server = WorldSettings.DEFAULTS;
	private static volatile int clientVerticalView;

	private ActiveSettings() {
	}

	/** The settings of the world this game's server runs; the defaults while none runs. */
	public static WorldSettings server() {
		return server;
	}

	public static void setServer(WorldSettings settings) {
		server = Objects.requireNonNull(settings, "settings");
	}

	/** How many cubes up and down the client draws at a render distance of {@code renderDistance}. */
	public static int clientVerticalView(int renderDistance) {
		int vertical = clientVerticalView;
		return vertical == 0 ? renderDistance : vertical;
	}

	/** What {@link #setClientVerticalView} was last told. */
	public static int clientVerticalViewSetting() {
		return clientVerticalView;
	}

	/** The vertical view distance of the world the client is in ({@link WorldSettings#verticalViewDistance}); 0 in none. */
	public static void setClientVerticalView(int verticalViewDistance) {
		clientVerticalView = verticalViewDistance;
	}
}
