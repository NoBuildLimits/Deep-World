/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.client.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import net.minecraft.client.multiplayer.ClientDebugSubscriber;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.world.level.chunk.LevelChunk;

/**
 * What vanilla's column and forget handlers do besides the column itself, for {@code CubeClient}
 * (everything-cubic step 20, Q8): the server sends no column or forget packet, so the client starts and
 * drops an X/Z's view on {@code deepworld:surface}, {@code deepworld:cube} and {@code deepworld:cube_forget}.
 *
 * <p>Targets: the private field {@code debugSubscriber} and the private method {@code enableChunkLight}.
 * Client thread.
 */
@Mixin(ClientPacketListener.class)
public interface ClientPacketListenerAccessor {

	/** Drops a forgotten X/Z's debug values, as vanilla's forget handler does. */
	@Accessor("debugSubscriber")
	ClientDebugSubscriber deepworld$debugSubscriber();

	/** Lights a new view's cubes and marks the sections around it for rebuilding, as vanilla's column handler does. */
	@Invoker("enableChunkLight")
	void deepworld$enableChunkLight(LevelChunk chunk, long x, long z);
}
