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
 * {@code deepworld:version}: the server sends its protocol and DeepWorld version, the client answers with
 * its own. A client that cannot receive it does not have DeepWorld (see {@code ClientCheck}).
 *
 * <p>This packet must never change, whatever the protocol: it is how two versions that cannot play together
 * find that out and say so.
 *
 * @param protocol {@code JoinRule#PROTOCOL}: what decides
 * @param version  a DeepWorld version as {@code fabric.mod.json} gives it, such as {@code 1.0.0}: only for messages
 */
public record VersionPayload(int protocol, String version) implements CustomPacketPayload {

	/** Longer versions are refused while decoding, so a client cannot make the server hold a large string. */
	public static final int MAX_VERSION_LENGTH = 256;

	public static final Type<VersionPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("deepworld", "version"));

	public static final StreamCodec<FriendlyByteBuf, VersionPayload> CODEC = StreamCodec.composite(
			ByteBufCodecs.VAR_INT, VersionPayload::protocol,
			ByteBufCodecs.stringUtf8(MAX_VERSION_LENGTH), VersionPayload::version, VersionPayload::new);

	@Override
	public Type<VersionPayload> type() {
		return TYPE;
	}
}
