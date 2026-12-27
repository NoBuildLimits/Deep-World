/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.mixin.cube;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import it.unimi.dsi.fastutil.longs.LongSet;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundChunkBatchFinishedPacket;
import net.minecraft.network.protocol.game.ClientboundChunkBatchStartPacket;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.PlayerChunkSender;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;

import io.github.leanderk007.deepworld.core.network.CubeBatch;
import io.github.leanderk007.deepworld.vanilla.cube.CubeSync;

/**
 * Sends a player the cubes they see (Step 1.6; everything-cubic step 19, Q8): holds what the connection was last
 * told about its view of cubes, as {@code PlayerChunkSender} holds the X/Zs still to send, and sends DeepWorld's
 * payloads in place of vanilla's column and forget packets. Vanilla's pace (how much per tick, the batch packets
 * the client acknowledges) stays, counted in cubes ({@link CubeBatch}); which cubes go is {@link CubeSync#sendCubes}'s.
 *
 * <p>Targets: the head of {@code sendNextChunks}, which the server calls for every player each tick, cancelled: vanilla
 * sends whole X/Zs, nearest first, where cubes go shell by shell; the head of {@code sendChunk}, cancelled: the X/Z's
 * cubes are queued instead of the column packet; and the forget packet's send in {@code dropChunk}, replaced by
 * {@code deepworld:cube_forget}. Server thread.
 */
@Mixin(PlayerChunkSender.class)
abstract class PlayerChunkSenderCubeMixin implements CubeSync.PlayerViewOwner {

	@Unique
	private final CubeSync.PlayerView deepworld$cubeView = new CubeSync.PlayerView();

	@Override
	public CubeSync.PlayerView deepworld$cubeView() {
		return this.deepworld$cubeView;
	}

	@Shadow
	@Final
	private LongSet pendingChunks;

	@Shadow
	@Final
	private boolean memoryConnection;

	@Shadow
	private float desiredChunksPerTick;

	@Shadow
	private float batchQuota;

	@Shadow
	private int unacknowledgedBatches;

	@Shadow
	private int maxUnacknowledgedBatches;

	@Shadow
	private static void sendChunk(ServerGamePacketListenerImpl connection, ServerLevel level, LevelChunk chunk) {
		throw new AssertionError();
	}

	@Inject(method = "sendNextChunks(Lnet/minecraft/server/level/ServerPlayer;)V", at = @At("HEAD"), cancellable = true)
	private void deepworld$sendNextCubes(ServerPlayer player, CallbackInfo ci) {
		ci.cancel();
		// The client knows its view before any cube of this tick.
		CubeSync.tick(player);
		// Every X/Z that is ready queues its cubes (sendChunk, below), so that the nearest of all of them go first.
		ServerLevel level = player.level();
		ChunkMap chunkMap = level.getChunkSource().chunkMap;
		for (long pos : this.pendingChunks.toLongArray()) {
			LevelChunk chunk = chunkMap.getChunkToSend(pos);
			if (chunk != null) {
				this.pendingChunks.remove(pos);
				sendChunk(player.connection, level, chunk);
			}
		}
		// Vanilla's pace.
		int budget = 0;
		if (this.unacknowledgedBatches < this.maxUnacknowledgedBatches) {
			this.batchQuota = Math.min(this.batchQuota + this.desiredChunksPerTick, Math.max(1.0F, this.desiredChunksPerTick));
			budget = CubeBatch.cubes(this.batchQuota, this.memoryConnection);
		}
		if (budget == 0 || !CubeSync.hasPending(player)) {
			CubeSync.sendCubes(player, 0);
			return;
		}
		this.unacknowledgedBatches++;
		player.connection.send(ClientboundChunkBatchStartPacket.INSTANCE);
		int sent = CubeSync.sendCubes(player, budget);
		player.connection.send(new ClientboundChunkBatchFinishedPacket(CubeBatch.columns(sent)));
		this.batchQuota -= (float) sent / CubeBatch.PER_COLUMN;
	}

	@Inject(method = "sendChunk(Lnet/minecraft/server/network/ServerGamePacketListenerImpl;Lnet/minecraft/server/level/ServerLevel;"
			+ "Lnet/minecraft/world/level/chunk/LevelChunk;)V", at = @At("HEAD"), cancellable = true)
	private static void deepworld$columnAsCubes(ServerGamePacketListenerImpl connection, ServerLevel level, LevelChunk chunk, CallbackInfo ci) {
		CubeSync.sendColumn(connection.player, level, chunk);
		// The rest of vanilla's method, without its column packet (and its debug log line).
		level.debugSynchronizers().startTrackingChunk(connection.player, chunk.getPos());
		ci.cancel();
	}

	@WrapOperation(method = "dropChunk(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/ChunkPos;)V", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/server/network/ServerGamePacketListenerImpl;send(Lnet/minecraft/network/protocol/Packet;)V"))
	private void deepworld$forgetAsCubes(ServerGamePacketListenerImpl connection, Packet<?> forgetPacket, Operation<Void> original,
			ServerPlayer player, ChunkPos pos) {
		CubeSync.forget(player, pos);
	}
}
