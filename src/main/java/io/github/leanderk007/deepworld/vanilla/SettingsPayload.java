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

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import io.github.leanderk007.deepworld.core.world.WorldSettings;

/**
 * A world's settings, on the channel {@code deepworld:settings}: the server tells a client that joins, and all when they
 * change; a client asks the server to change them ({@link WorldSettingsSync}).
 *
 * @param settings the settings
 * @param cores    how many generation threads the server's processor has cores for; no matter in a request
 */
public record SettingsPayload(WorldSettings settings, int cores) implements CustomPacketPayload {

	public static final Type<SettingsPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("deepworld", "settings"));

	/** What is read is clamped: neither side trusts the other's numbers. */
	public static final StreamCodec<FriendlyByteBuf, SettingsPayload> CODEC = StreamCodec.of((buf, payload) -> {
		buf.writeVarInt(payload.settings.verticalViewDistance());
		buf.writeLong(payload.settings.voidDepth());
		buf.writeVarInt(payload.settings.verticalSimulationDistance());
		buf.writeVarInt(payload.settings.generationThreads());
		buf.writeVarInt(payload.cores);
	}, buf -> new SettingsPayload(WorldSettings.clamped(buf.readVarInt(), buf.readLong(), buf.readVarInt(), buf.readVarInt()),
			Math.clamp(buf.readVarInt(), 1, WorldSettings.MAX_THREADS)));

	@Override
	public Type<SettingsPayload> type() {
		return TYPE;
	}
}
