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

import java.util.function.Consumer;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationNetworking;

import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.network.ConfigurationTask;

import io.github.leanderk007.deepworld.core.network.JoinRule;
import io.github.leanderk007.deepworld.vanilla.VersionPayload;

/**
 * The server's half of "the client needs the mod" (the client's is in {@code DeepWorldClient}),
 * with Fabric API's configuration-phase networking. While a client configures, the server checks
 * that it can receive {@link VersionPayload}, which only a client with DeepWorld has registered a
 * receiver for; a client that cannot is disconnected with {@link JoinRule#withoutDeepWorld}. A
 * client that can is sent the server's {@link JoinRule#PROTOCOL} and version as a configuration task and
 * must answer with its own; the task completes, and the client joins, only if the protocols are the same,
 * whatever the versions ({@link JoinRule#refusal}). Applies to dedicated servers and to a singleplayer world opened to
 * LAN alike; the host's own client passes, having the same mod.
 *
 * <p>Threads: Fabric runs the configuration event and the configuration receivers on the
 * connection's network thread, not the server thread. Nothing here touches the game state; the
 * only shared data is the immutable payload.
 */
public final class ClientCheck {

	private ClientCheck() {
	}

	/** Called once from the main entry point, on both the client and the dedicated server. */
	public static void register() {
		// Both directions use the same payload: the server sends its protocol and version, the client its own.
		PayloadTypeRegistry.clientboundConfiguration().register(VersionPayload.TYPE, VersionPayload.CODEC);
		PayloadTypeRegistry.serverboundConfiguration().register(VersionPayload.TYPE, VersionPayload.CODEC);

		String serverVersion = DeepWorld.modVersion();

		// Network thread.
		ServerConfigurationConnectionEvents.CONFIGURE.register((listener, server) -> {
			if (ServerConfigurationNetworking.canSend(listener, VersionPayload.TYPE)) {
				listener.addTask(new VersionTask(serverVersion));
			} else {
				listener.disconnect(Component.literal(JoinRule.withoutDeepWorld(serverVersion)));
			}
		});

		// Network thread. The client's answer to the version task.
		ServerConfigurationNetworking.registerGlobalReceiver(VersionPayload.TYPE, (payload, context) -> {
			var refusal = JoinRule.refusal(JoinRule.PROTOCOL, serverVersion, payload.protocol(), payload.version());
			if (refusal.isPresent()) {
				DeepWorld.LOGGER.info("DeepWorld refused a client with DeepWorld {}, protocol {} (this server runs {}, protocol {})",
						payload.version(), payload.protocol(), serverVersion, JoinRule.PROTOCOL);
				context.packetListener().disconnect(Component.literal(refusal.get()));
			} else {
				context.packetListener().completeTask(VersionTask.TYPE);
			}
		});
	}

	/** Sends the server's protocol and version; completed when the client answers with the same protocol. */
	private record VersionTask(String serverVersion) implements ConfigurationTask {
		static final ConfigurationTask.Type TYPE = new ConfigurationTask.Type(VersionPayload.TYPE.id().toString());

		@Override
		public void start(Consumer<Packet<?>> sender) {
			sender.accept(ServerConfigurationNetworking.createClientboundPacket(new VersionPayload(JoinRule.PROTOCOL, serverVersion)));
		}

		@Override
		public ConfigurationTask.Type type() {
			return TYPE;
		}
	}
}
