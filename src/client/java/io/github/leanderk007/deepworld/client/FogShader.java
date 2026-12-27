/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.client;

/**
 * Makes the render distance fog close up and down where the vertical view distance ends (world settings). The fog's
 * shader measures heights as it does distances across; with this they are first scaled by {@code FogData#verticalScale},
 * which the patched {@code FogRenderer} puts at the end of the fog's numbers.
 *
 * <p>The game's shader file is changed as it is loaded, and is not shipped. A resource pack's that does not look
 * like the game's is left alone: its fog then closes as far up and down as across.
 */
public final class FogShader {

	private static final String LAST_NUMBER = "float FogCloudsEnd;";
	private static final String HEIGHT = "abs(pos.y)";

	private FogShader() {
	}

	/** The fog shader {@code source} with heights scaled. Any thread. */
	public static String scaleHeights(String source) {
		if (!source.contains(LAST_NUMBER) || !source.contains(HEIGHT)) {
			return source;
		}
		return source.replace(LAST_NUMBER, LAST_NUMBER + "\n    float DeepWorldFogVerticalScale;").replace(HEIGHT, HEIGHT + " * DeepWorldFogVerticalScale");
	}
}
