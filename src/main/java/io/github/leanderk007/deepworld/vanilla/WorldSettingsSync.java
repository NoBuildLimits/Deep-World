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

import java.io.IOException;
import java.nio.file.Path;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.level.storage.LevelResource;

import io.github.leanderk007.deepworld.DeepWorld;
import io.github.leanderk007.deepworld.core.world.ActiveSettings;
import io.github.leanderk007.deepworld.core.world.DeepWorldMarker;
import io.github.leanderk007.deepworld.core.world.WorldSettings;
import io.github.leanderk007.deepworld.vanilla.cube.CubeQueries;

/**
 * The server's half of a world's settings (the client's is {@code SettingsClient}): reads them from the world's marker as
 * the server starts, tells clients, and changes and saves them when a player who may asks to. Operators may (command
 * level 3), and the owner of a singleplayer world always.
 *
 * <p>Server thread throughout (Fabric hands play payloads to it).
 */
public final class WorldSettingsSync {

	private WorldSettingsSync() {
	}

	/** Called once from the main entry point, on both the client and the dedicated server. */
	public static void register() {
		PayloadTypeRegistry.clientboundPlay().register(SettingsPayload.TYPE, SettingsPayload.CODEC);
		PayloadTypeRegistry.serverboundPlay().register(SettingsPayload.TYPE, SettingsPayload.CODEC);
		// Before any level, and so any ticket or generation job.
		ServerLifecycleEvents.SERVER_STARTING.register(WorldSettingsSync::load);
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> ActiveSettings.setServer(WorldSettings.DEFAULTS));
		ServerPlayConnectionEvents.JOIN.register((connection, sender, server) -> ServerPlayNetworking.send(connection.player, payload()));
		ServerPlayNetworking.registerGlobalReceiver(SettingsPayload.TYPE, (payload, context) -> {
			if (mayChange(context.player())) {
				change(context.server(), payload.settings());
			} else {
				// The client drew its own conclusions from what it asked for.
				ServerPlayNetworking.send(context.player(), payload());
			}
		});
	}

	private static SettingsPayload payload() {
		return new SettingsPayload(ActiveSettings.server(), Runtime.getRuntime().availableProcessors());
	}

	private static boolean mayChange(ServerPlayer player) {
		return player.permissions().hasPermission(Permissions.COMMANDS_ADMIN)
				|| player.level().getServer().isSingleplayerOwner(player.nameAndId());
	}

	private static Path folder(MinecraftServer server) {
		return server.getWorldPath(LevelResource.ROOT).normalize();
	}

	private static void load(MinecraftServer server) {
		WorldSettings settings = WorldSettings.DEFAULTS;
		try {
			// No marker yet: a vanilla world about to be converted.
			settings = DeepWorldMarker.read(folder(server)).map(marker -> WorldSettings.of(marker.settings())).orElse(settings);
		} catch (IOException e) {
			// The marker gate refuses the world, and says why.
			DeepWorld.LOGGER.warn("DeepWorld could not read the world's settings: {}", e.toString());
		}
		ActiveSettings.setServer(settings);
		GenerationJob.setThreads(settings.threads(GenerationJob.AUTOMATIC_THREADS, Runtime.getRuntime().availableProcessors()));
	}

	/** Saves {@code settings} and puts them into effect; the generation threads wait until the world next opens. */
	public static void change(MinecraftServer server, WorldSettings settings) {
		if (!settings.equals(ActiveSettings.server())) {
			try {
				Path folder = folder(server);
				DeepWorldMarker marker = DeepWorldMarker.read(folder).orElseThrow(() -> new IOException("the world has no " + DeepWorldMarker.FILE_NAME));
				settings.in(marker).write(folder);
			} catch (IOException e) {
				// In effect all the same, until the world closes.
				DeepWorld.LOGGER.error("DeepWorld could not save the world's settings", e);
			}
			ActiveSettings.setServer(settings);
			for (ServerLevel level : server.getAllLevels()) {
				CubeQueries.tickets(level).setSettings(settings);
			}
		}
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			ServerPlayNetworking.send(player, payload());
		}
	}
}
