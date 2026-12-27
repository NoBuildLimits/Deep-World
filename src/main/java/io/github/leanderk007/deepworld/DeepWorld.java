/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld;

import java.io.IOException;
import java.nio.file.Path;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;

import net.minecraft.resources.Identifier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.github.leanderk007.deepworld.core.world.WorldNote;

/**
 * The Fabric entry point. Everything loader-specific that is not a mixin lives here, in
 * {@link ClientCheck} or in the {@code compat} package; the storage itself is wired in by the mixins.
 */
public class DeepWorld implements ModInitializer {
	public static final String MOD_ID = "deepworld";

	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	@Override
	public void onInitialize() {
		// A client without DeepWorld, or with another version of it, is refused while it configures.
		ClientCheck.register();
		// What the server sends about cubes (Step 1.6); the client registers its receivers in DeepWorldClient.
		io.github.leanderk007.deepworld.vanilla.cube.CubePayloads.register();
		// A boss's player-equivalent ticket goes with the boss (everything-cubic step 22).
		io.github.leanderk007.deepworld.vanilla.cube.BossTicket.register();
		// The world's settings (Options, DeepWorld).
		io.github.leanderk007.deepworld.vanilla.WorldSettingsSync.register();
	}

	/** The installed mod version, or "unknown"; keeps loader lookups out of core. */
	public static String modVersion() {
		return FabricLoader.getInstance().getModContainer(MOD_ID)
				.map(c -> c.getMetadata().getVersion().getFriendlyString())
				.orElse("unknown");
	}

	/**
	 * What a client must match to join: the mod version, and the fingerprint of the game jar where it was made from the
	 * shipped delta, so that two builds with one version string do not join each other. Just the version in development.
	 */
	public static String buildId() {
		String fingerprint = io.github.leanderk007.deepworld.core.install.GameDelta.fingerprintOf(DeepWorld.class.getClassLoader());
		return fingerprint == null || fingerprint.length() < 12 ? modVersion() : modVersion() + "+" + fingerprint.substring(0, 12);
	}

	/**
	 * Leaves {@link WorldNote} in a world folder the marker gate has let through. A convenience: a
	 * failure is logged and never stops the world from opening. Called on the thread that opens the
	 * world (the dedicated server's main thread, or the render thread).
	 */
	public static void leaveWorldNote(Path worldRoot) {
		try {
			WorldNote.ensure(worldRoot);
		} catch (IOException | RuntimeException e) {
			LOGGER.warn("DeepWorld could not write {} into '{}': {}", WorldNote.FILE_NAME, worldRoot, e.toString());
		}
	}

	public static Identifier id(String path) {
		return Identifier.fromNamespaceAndPath(MOD_ID, path);
	}
}
