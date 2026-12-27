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
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * The one packet DeepWorld sends, in the configuration phase and in both directions on the channel
 * {@code deepworld:version}: the server sends its DeepWorld version, the client answers with its
 * own. A client that cannot receive it does not have DeepWorld (see {@code ClientCheck}).
 *
 * @param version a DeepWorld version as {@code fabric.mod.json} gives it, such as {@code 2.0.0}, followed by
 *                {@code +} and the start of the game jar's fingerprint where the game was made from the shipped delta
 *                ({@code DeepWorld#buildId})
 */
public record VersionPayload(String version) implements CustomPacketPayload {

	/** Longer versions are refused while decoding, so a client cannot make the server hold a large string. */
	public static final int MAX_VERSION_LENGTH = 256;

	public static final Type<VersionPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("deepworld", "version"));

	public static final StreamCodec<FriendlyByteBuf, VersionPayload> CODEC = StreamCodec.composite(
			ByteBufCodecs.stringUtf8(MAX_VERSION_LENGTH), VersionPayload::version, VersionPayload::new);

	@Override
	public Type<VersionPayload> type() {
		return TYPE;
	}
}
