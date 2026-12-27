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

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationNetworking;

import io.github.leanderk007.deepworld.DeepWorld;
import io.github.leanderk007.deepworld.vanilla.VersionPayload;

/**
 * The client's half of "the client needs the mod" (the server's is {@code ClientCheck}). Registering
 * the receiver is what advertises the {@code deepworld:version} channel to the server; the receiver
 * answers the server's version with this client's own. The server decides; the client only answers.
 */
public class DeepWorldClient implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		String clientVersion = DeepWorld.buildId();
		// Network thread (Fabric handles configuration packets there); sends only an immutable string.
		ClientConfigurationNetworking.registerGlobalReceiver(VersionPayload.TYPE,
				(payload, context) -> context.responseSender().sendPacket(new VersionPayload(clientVersion)));
		// Cubes from the server (Step 1.6).
		CubeClient.register();
		// The world's settings (Options, DeepWorld).
		SettingsClient.register();
	}
}
