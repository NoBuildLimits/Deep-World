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

import org.jspecify.annotations.Nullable;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.server.permissions.Permissions;

import io.github.leanderk007.deepworld.core.world.ActiveSettings;
import io.github.leanderk007.deepworld.core.world.WorldSettings;
import io.github.leanderk007.deepworld.vanilla.SettingsPayload;

/**
 * The client's half of a world's settings (the server's is {@code WorldSettingsSync}): what the server said they are,
 * and asking it to change them.
 */
public final class SettingsClient {

	/** What the server said last; {@code null} in no world. Written on the client and the network thread. */
	private static volatile @Nullable SettingsPayload current;

	private SettingsClient() {
	}

	public static void register() {
		// Client thread.
		ClientPlayNetworking.registerGlobalReceiver(SettingsPayload.TYPE, (payload, context) -> take(context.client(), payload));
		// The next world is told its own. Any thread.
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> {
			current = null;
			ActiveSettings.setClientVerticalView(0);
		});
	}

	private static void take(Minecraft client, SettingsPayload payload) {
		current = payload;
		int vertical = payload.settings().verticalViewDistance();
		if (vertical != ActiveSettings.clientVerticalViewSetting()) {
			ActiveSettings.setClientVerticalView(vertical);
			// The grid of drawn sections has another height now.
			client.levelExtractor.allChanged();
		}
	}

	/** The settings of the world the client is in, or {@code null} in none. */
	public static @Nullable SettingsPayload current() {
		return current;
	}

	/** Whether the server will take a change from this player; it decides by itself ({@code WorldSettingsSync}). */
	public static boolean mayChange(Minecraft client) {
		return client.player != null
				&& (client.hasSingleplayerServer() || client.player.permissions().hasPermission(Permissions.COMMANDS_ADMIN));
	}

	/** Asks the server for {@code settings}; it answers with what they are then. */
	public static void change(WorldSettings settings) {
		if (current != null && ClientPlayNetworking.canSend(SettingsPayload.TYPE)) {
			ClientPlayNetworking.send(new SettingsPayload(settings, 1));
		}
	}
}
