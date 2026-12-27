/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.vanilla.cube;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.phys.Vec3;

import io.github.leanderk007.deepworld.core.network.CubeView;
import io.github.leanderk007.deepworld.core.network.LoadOrder;
import io.github.leanderk007.deepworld.core.world.ActiveSettings;
import io.github.leanderk007.deepworld.core.world.VerticalExtent;

/**
 * Sends cubes to the players who see them (Step 1.6, "Network", "Vertical view distance"; everything-cubic
 * step 19, Q8).
 *
 * <p>A player sees the cubes of the X/Zs vanilla tracks for them that lie within the view distance
 * (plus one) of the cube the player is in, above and below ({@link CubeView}, the player's 3D view).
 * Vanilla's column packet and forget packet are not sent; vanilla's machinery still decides when an X/Z
 * enters or leaves the view, and this class sends:
 *
 * <ul>
 *   <li>when the view first holds a cube at an X/Z, its cubes in the player's view ({@link #sendColumn}, {@link #sendCubes}),
 *       and with the first of them its 2D data ({@code deepworld:surface}: heightmap tops and sky light sources); the 2D
 *       data again whenever a block changes the sky light sources or the top of a heightmap kind the client uses ({@link #broadcastLight});
 *   <li>when the view holds no cube at an X/Z any more, {@code deepworld:cube_forget} ({@link #forget});
 *   <li>when the player's cube Y or vertical view distance changes, the new view ({@code deepworld:cube_view},
 *       on which the client forgets what left it) and the cubes that entered it ({@link #tick},
 *       {@link #sendCubes});
 *   <li>a cube that came into memory later, to everyone who sees it ({@link #broadcastCube}), and the cubes
 *       whose biomes {@code /fillbiome} changed ({@link #resendBiomes});
 *   <li>the sky light of the lowest cube above the view that holds any ({@link #sendSkyAbove}): what
 *       lies below it and holds no light of its own takes its light from that cube's lowest layer;
 *   <li>a cube's light when it changed ({@link #broadcastLight}), to everyone who sees the cube, not
 *       only to players at the border of their view as vanilla does: a client cannot work out the
 *       light of a cube from cubes above or below that it was never sent.
 * </ul>
 *
 * <p>A cube is sent if it holds blocks (the band's cubes always, a loaded cube outside the band) or
 * light. Server thread throughout.
 */
public final class CubeSync {

	/** X/Zs whose sky light above the view is sent per tick and player. */
	private static final int SKY_ABOVE_PER_TICK = 128;

	private CubeSync() {
	}

	/** What one connection was last told about its view of cubes, and the cubes still to send it. On {@code PlayerChunkSender}. */
	public static final class PlayerView {
		private ServerPlayer player;
		private ServerLevel level;
		private long centreY;
		/** The vertical view distance; -1 before the client was told. */
		private int verticalDistance = -1;
		private final CubeSendQueue pending = new CubeSendQueue();
		/** X/Zs ({@code ChunkPos} longs) with cubes in {@link #pending} whose 2D data the client has not been sent. */
		private final LongOpenHashSet unstarted = new LongOpenHashSet();
		/** Columns ({@code ChunkPos} longs) whose sky light above the view is still to send. */
		private final LongLinkedOpenHashSet pendingSkyAbove = new LongLinkedOpenHashSet();

		private void reset(ServerPlayer player, ServerLevel level) {
			this.player = player;
			this.level = level;
			this.verticalDistance = -1;
			this.pending.clear();
			this.unstarted.clear();
			this.pendingSkyAbove.clear();
		}
	}

	/** Implemented by {@code PlayerChunkSender} through a mixin. */
	public interface PlayerViewOwner {
		PlayerView deepworld$cubeView();
	}

	/** How far up and down the player of {@code tracked} sees, by the world's settings. */
	private static int verticalDistance(ChunkTrackingView.Positioned tracked) {
		return ActiveSettings.server().verticalView(tracked.viewDistance());
	}

	private static PlayerView viewOf(ServerPlayer player) {
		return ((PlayerViewOwner) player.connection.chunkSender).deepworld$cubeView();
	}

	/**
	 * Each tick and player, before vanilla sends the player's next columns: tells the client its view of cubes
	 * if the player's cube Y, vertical view distance, level or self changed, and queues the cubes that entered the view in
	 * the columns already sent ({@link #sendCubes} sends them).
	 */
	public static void tick(ServerPlayer player) {
		PlayerView view = viewOf(player);
		ServerLevel level = player.level();
		if (view.player != player || view.level != level) {
			// A respawn or a change of dimension: the client has a new level and knows nothing; every column is sent again.
			view.reset(player, level);
		}
		if (!(player.getChunkTrackingView() instanceof ChunkTrackingView.Positioned tracked)) {
			return;
		}
		int verticalDistance = verticalDistance(tracked);
		long centreY = player.getLastSectionPos().y();
		if (view.verticalDistance != verticalDistance || view.centreY != centreY) {
			ServerPlayNetworking.send(player, new CubePayloads.View(centreY, verticalDistance));
			if (view.verticalDistance >= 0) {
				queueEntered(player, level, tracked, view, centreY, verticalDistance);
			}
			view.centreY = centreY;
			view.verticalDistance = verticalDistance;
		}
		drainSkyAbove(player, level, view);
	}

	/** Queues, in every column the client has, the cubes inside the new view that were outside the old one. */
	private static void queueEntered(ServerPlayer player, ServerLevel level, ChunkTrackingView.Positioned tracked, PlayerView view, long centreY,
			int verticalDistance) {
		VerticalExtent extent = extentOf(level);
		long min = Math.max(extent.minSectionY(), CubeView.min(centreY, verticalDistance));
		long max = Math.min(extent.maxSectionY(), CubeView.max(centreY, verticalDistance));
		long oldCentreY = view.centreY;
		int oldVerticalDistance = view.verticalDistance;
		ChunkMap chunkMap = level.getChunkSource().chunkMap;
		LevelLightEngine light = level.getLightEngine();
		tracked.forEach(pos -> {
			if (!chunkMap.isChunkTracked(player, pos.x(), pos.z())) {
				return;
			}
			LevelChunk chunk = level.getChunkSource().getChunkNow(pos.x(), pos.z());
			if (chunk == null) {
				return;
			}
			for (long sectionY = min; sectionY <= max; sectionY++) {
				if (!CubeView.contains(oldCentreY, oldVerticalDistance, sectionY) && hasAnything(chunk, light, sectionY)) {
					view.pending.add(SectionPos.asLong(pos.x(), sectionY, pos.z()));
				}
			}
			// The view moved: another cube may be the lowest above it that holds sky light (after a jump, none the client holds).
			view.pendingSkyAbove.add(pos.pack());
		});
	}

	/** Sends the sky light above the view of X/Zs the player's client holds, some of it each tick. */
	private static void drainSkyAbove(ServerPlayer player, ServerLevel level, PlayerView view) {
		ChunkMap chunkMap = level.getChunkSource().chunkMap;
		LevelLightEngine light = level.getLightEngine();
		long max = CubeView.max(view.centreY, view.verticalDistance);
		for (int sent = 0; sent < SKY_ABOVE_PER_TICK && !view.pendingSkyAbove.isEmpty(); sent++) {
			long column = view.pendingSkyAbove.removeFirstLong();
			if (chunkMap.isChunkTracked(player, ChunkPos.getX(column), ChunkPos.getZ(column))) {
				sendSkyAbove(player, light, ChunkPos.unpack(column), max);
			}
		}
	}

	/** Whether cubes, or X/Zs without any, wait to be sent to {@code player}. */
	public static boolean hasPending(ServerPlayer player) {
		PlayerView view = viewOf(player);
		return !view.pending.isEmpty() || !view.unstarted.isEmpty();
	}

	/**
	 * Sends {@code player} cubes that wait, in the order of {@link LoadOrder}: shell by shell around the player, what the
	 * player looks at first. {@code budget} in all, and those right around the player whatever it is: the client takes a
	 * cube it was not sent for air, and the player would fall through it.
	 *
	 * @return how many were sent
	 */
	public static int sendCubes(ServerPlayer player, int budget) {
		PlayerView view = viewOf(player);
		ServerLevel level = player.level();
		ChunkMap chunkMap = level.getChunkSource().chunkMap;
		LevelLightEngine light = level.getLightEngine();
		SectionPos centre = player.getLastSectionPos();
		Vec3 look = player.getLookAngle();
		long[] cubes = view.pending.take(budget, LoadOrder.AT_ONCE,
				cube -> CubeView.contains(view.centreY, view.verticalDistance, SectionPos.y(cube))
						&& chunkMap.isChunkTracked(player, SectionPos.x(cube), SectionPos.z(cube)),
				cube -> LoadOrder.cube(SectionPos.x(cube) - centre.x(), SectionPos.y(cube) - centre.y(), SectionPos.z(cube) - centre.z(),
						look.x, look.y, look.z));
		// Block entities by X/Z and cube, once per X/Z, rather than all of an X/Z's looked through for every cube.
		Long2ObjectOpenHashMap<Long2ObjectOpenHashMap<List<BlockEntity>>> blockEntities = new Long2ObjectOpenHashMap<>();
		int sent = 0;
		for (long cube : cubes) {
			LevelChunk chunk = level.getChunkSource().getChunkNow(SectionPos.x(cube), SectionPos.z(cube));
			if (chunk == null) {
				continue;
			}
			long column = chunk.getPos().pack();
			Long2ObjectOpenHashMap<List<BlockEntity>> ofColumn = blockEntities.get(column);
			if (ofColumn == null) {
				ofColumn = blockEntitiesByCube(chunk);
				blockEntities.put(column, ofColumn);
			}
			long sectionY = SectionPos.y(cube);
			CubePayloads.Cube payload = cubePayload(chunk, light, sectionY, ofColumn.getOrDefault(sectionY, List.of()));
			if (payload != null) {
				startColumn(player, level, view, chunk);
				ServerPlayNetworking.send(player, payload);
				sent++;
			}
		}
		if (view.pending.isEmpty() && !view.unstarted.isEmpty()) {
			// X/Zs whose cubes all left the view, or turned out to hold nothing, before one was sent: the client still needs the X/Z.
			for (long column : view.unstarted.toLongArray()) {
				LevelChunk chunk = chunkMap.isChunkTracked(player, ChunkPos.getX(column), ChunkPos.getZ(column))
						? level.getChunkSource().getChunkNow(ChunkPos.getX(column), ChunkPos.getZ(column))
						: null;
				if (chunk != null) {
					startColumn(player, level, view, chunk);
				}
			}
			view.unstarted.clear();
		}
		return sent;
	}

	private static Long2ObjectOpenHashMap<List<BlockEntity>> blockEntitiesByCube(LevelChunk chunk) {
		Long2ObjectOpenHashMap<List<BlockEntity>> byCube = new Long2ObjectOpenHashMap<>();
		for (BlockEntity blockEntity : chunk.getBlockEntities().values()) {
			byCube.computeIfAbsent(SectionPos.blockToSectionCoord(blockEntity.getBlockPos().getY()), y -> new ArrayList<>()).add(blockEntity);
		}
		return byCube;
	}

	/**
	 * Sends the 2D data of {@code chunk}'s X/Z, if the client has not been sent it yet: the client's view of the X/Z starts
	 * with it, and its light engine reads the sky light sources (Goal 4) when the cubes' blocks arrive. So it goes with the
	 * first cube there and not before: an X/Z the client holds without its cubes is open air to it.
	 */
	private static void startColumn(ServerPlayer player, ServerLevel level, PlayerView view, LevelChunk chunk) {
		ChunkPos pos = chunk.getPos();
		if (!view.unstarted.remove(pos.pack())) {
			return;
		}
		ServerPlayNetworking.send(player, surfacePayload(chunk));
		if (view.verticalDistance >= 0) {
			view.pendingSkyAbove.remove(pos.pack());
			sendSkyAbove(player, level.getLightEngine(), pos, CubeView.max(view.centreY, view.verticalDistance));
		}
	}

	/**
	 * In place of vanilla's column packet, when {@code player}'s view first holds a cube at {@code chunk}'s X/Z: queues its
	 * cubes in the player's view ({@link #sendCubes}); the X/Z's 2D data goes with the first of them.
	 */
	public static void sendColumn(ServerPlayer player, ServerLevel level, LevelChunk chunk) {
		PlayerView view = viewOf(player);
		ChunkPos pos = chunk.getPos();
		view.unstarted.add(pos.pack());
		boolean queued = false;
		if (view.verticalDistance >= 0) {
			VerticalExtent extent = chunk.getShape().extent();
			long min = Math.max(extent.minSectionY(), CubeView.min(view.centreY, view.verticalDistance));
			long max = Math.min(extent.maxSectionY(), CubeView.max(view.centreY, view.verticalDistance));
			LevelLightEngine light = level.getLightEngine();
			for (long sectionY = min; sectionY <= max; sectionY++) {
				if (hasAnything(chunk, light, sectionY)) {
					view.pending.add(SectionPos.asLong(pos.x(), sectionY, pos.z()));
					queued = true;
				}
			}
		}
		if (!queued) {
			startColumn(player, level, view, chunk);
		}
	}

	/**
	 * Sends the sky light of the lowest cube above the player's view (its top is {@code max}) that holds any, if there
	 * is one (Goal 4, "Daylight"): whatever lies below it in the view and holds no light of its own has that cube's
	 * lowest layer of light, on the server and so on the client.
	 */
	private static void sendSkyAbove(ServerPlayer player, LevelLightEngine light, ChunkPos pos, long max) {
		long above = light.nextSkySectionAbove(pos, max);
		if (above != Long.MIN_VALUE) {
			CubePayloads.Light payload = skyLightPayload(light, pos, above, false);
			if (payload != null) {
				ServerPlayNetworking.send(player, payload);
			}
		}
	}

	/** The sky light of section {@code sectionY}; if it holds none, {@code null}, or with {@code removed} the word that it is gone. */
	private static CubePayloads.Light skyLightPayload(LevelLightEngine light, ChunkPos pos, long sectionY, boolean removed) {
		DataLayer layer = light.getLayerListener(LightLayer.SKY).getDataLayerData(SectionPos.of(pos, sectionY));
		byte[] none = new byte[0];
		if (layer == null) {
			return removed ? new CubePayloads.Light(pos.x(), sectionY, pos.z(), new CubePayloads.LightData(CubePayloads.LIGHT_REMOVED, none, CubePayloads.LIGHT_ABSENT, none)) : null;
		}
		return new CubePayloads.Light(pos.x(), sectionY, pos.z(), new CubePayloads.LightData(state(layer), bytes(layer, none), CubePayloads.LIGHT_ABSENT, none));
	}

	/** In place of vanilla's forget packet: {@code player}'s view holds no cube at {@code pos} any more. */
	public static void forget(ServerPlayer player, ChunkPos pos) {
		viewOf(player).unstarted.remove(pos.pack());
		ServerPlayNetworking.send(player, new CubePayloads.Forget(pos.x(), pos.z()));
	}

	/** The 2D data of {@code chunk}'s X/Z as the clients take it: the heightmap kinds they use and the sky light sources. */
	private static CubePayloads.Surface surfacePayload(LevelChunk chunk) {
		java.util.Map<Heightmap.Types, long[]> heightmaps = new java.util.EnumMap<>(Heightmap.Types.class);
		for (java.util.Map.Entry<Heightmap.Types, Heightmap> entry : chunk.getHeightmaps()) {
			if (entry.getKey().sendToClient()) {
				heightmaps.put(entry.getKey(), entry.getValue().getRawData());
			}
		}
		ChunkPos pos = chunk.getPos();
		return new CubePayloads.Surface(pos.x(), pos.z(), heightmaps, chunk.getSkyLightSources().copyLowestSourceYs());
	}

	/** Sends cube {@code sectionY} of {@code chunk} as it is now to every player who sees it (a cube that came into memory, or whose biomes changed). */
	public static void broadcastCube(ServerLevel level, LevelChunk chunk, long sectionY) {
		List<ServerPlayer> players = level.getChunkSource().chunkMap.getPlayers(chunk.getPos(), false);
		CubePayloads.Cube payload = null;
		for (ServerPlayer player : players) {
			if (ChunkHolder.seesCube(player, chunk.getPos().x(), sectionY, chunk.getPos().z())) {
				if (payload == null) {
					payload = cubePayload(chunk, level.getLightEngine(), sectionY);
					if (payload == null) {
						return;
					}
				}
				PlayerView view = viewOf(player);
				view.pending.remove(SectionPos.asLong(chunk.getPos().x(), sectionY, chunk.getPos().z()));
				startColumn(player, level, view, chunk);
				ServerPlayNetworking.send(player, payload);
			}
		}
	}

	/**
	 * In place of vanilla's biome packet after {@code /fillbiome} (everything-cubic step 19): each cube in memory of
	 * {@code chunks}, whose biomes may have changed, is sent again, with its biomes, to every player who sees it.
	 */
	public static void resendBiomes(ServerLevel level, List<ChunkAccess> chunks) {
		for (ChunkAccess access : chunks) {
			LevelChunk chunk = access instanceof LevelChunk levelChunk ? levelChunk : level.getChunkSource().getChunkNow(access.getPos().x(), access.getPos().z());
			if (chunk == null) {
				continue;
			}
			for (long sectionY : chunk.getLoadedCubeYs()) {
				if (chunk.getLoadedCube(sectionY) != null) {
					broadcastCube(level, chunk, sectionY);
				}
			}
		}
	}

	/**
	 * Before vanilla broadcasts a column's block changes: the light of the sections that changed, each to the
	 * players who see that cube. Takes the holder's changed light sections.
	 */
	public static void broadcastLight(ChunkHolder holder, LevelChunk chunk) {
		long[] sky = holder.takeChangedLightSections(LightLayer.SKY);
		long[] block = holder.takeChangedLightSections(LightLayer.BLOCK);
		boolean sourcesChanged = chunk.getSkyLightSources().takeChangedForClients();
		for (java.util.Map.Entry<Heightmap.Types, Heightmap> entry : chunk.getHeightmaps()) {
			// Every kind is taken (no short-circuit), so none carries an old change into a later tick.
			if (entry.getKey().sendToClient() && entry.getValue().takeChangedForClients()) {
				sourcesChanged = true;
			}
		}
		if (sky.length == 0 && block.length == 0 && !sourcesChanged || !(chunk.getLevel() instanceof ServerLevel level)) {
			return;
		}
		List<ServerPlayer> players = level.getChunkSource().chunkMap.getPlayers(chunk.getPos(), false);
		if (players.isEmpty()) {
			return;
		}
		if (sourcesChanged) {
			// A block changed what sees the sky or a client heightmap's top at this X/Z (Goal 4): its 2D data again, to every
			// player whose view holds a cube there. Before the block changes, so the client's own update of its tops finds them set.
			CubePayloads.Surface surface = surfacePayload(chunk);
			players.forEach(player -> ServerPlayNetworking.send(player, surface));
		}
		it.unimi.dsi.fastutil.longs.LongOpenHashSet skySet = new it.unimi.dsi.fastutil.longs.LongOpenHashSet(sky);
		it.unimi.dsi.fastutil.longs.LongOpenHashSet blockSet = new it.unimi.dsi.fastutil.longs.LongOpenHashSet(block);
		it.unimi.dsi.fastutil.longs.LongOpenHashSet all = new it.unimi.dsi.fastutil.longs.LongOpenHashSet(skySet);
		all.addAll(blockSet);
		LevelLightEngine light = level.getLightEngine();
		ChunkPos pos = chunk.getPos();
		byte[] none = new byte[0];
		for (long sectionY : all) {
			CubePayloads.Light payload = null;
			CubePayloads.Light skyOnly = null;
			for (ServerPlayer player : players) {
				if (ChunkHolder.seesCube(player, pos.x(), sectionY, pos.z())) {
					if (payload == null) {
						SectionPos sectionPos = SectionPos.of(pos, sectionY);
						DataLayer skyLayer = light.getLayerListener(LightLayer.SKY).getDataLayerData(sectionPos);
						DataLayer blockLayer = light.getLayerListener(LightLayer.BLOCK).getDataLayerData(sectionPos);
						// A layer that changed and is no longer there is gone; one that did not change is left out.
						payload = new CubePayloads.Light(pos.x(), sectionY, pos.z(), new CubePayloads.LightData(
								skySet.contains(sectionY) ? changedState(skyLayer) : CubePayloads.LIGHT_ABSENT, skySet.contains(sectionY) ? bytes(skyLayer, none) : none,
								blockSet.contains(sectionY) ? changedState(blockLayer) : CubePayloads.LIGHT_ABSENT, blockSet.contains(sectionY) ? bytes(blockLayer, none) : none));
					}
					ServerPlayNetworking.send(player, payload);
				} else if (skySet.contains(sectionY) && player.getChunkTrackingView() instanceof ChunkTrackingView.Positioned tracked) {
					// Above this player's view: it matters if it is, or was, the lowest cube above the view that holds sky light.
					long max = CubeView.max(player.getLastSectionPos().y(), verticalDistance(tracked));
					if (sectionY <= max) {
						continue;
					}
					long lowestAbove = light.nextSkySectionAbove(pos, max);
					if (lowestAbove == sectionY) {
						if (skyOnly == null) {
							skyOnly = skyLightPayload(light, pos, sectionY, true);
						}
						ServerPlayNetworking.send(player, skyOnly);
					} else if (lowestAbove == Long.MIN_VALUE || lowestAbove > sectionY) {
						// It holds no sky light any more: gone, and the next one above takes its place.
						ServerPlayNetworking.send(player, skyLightPayload(light, pos, sectionY, true));
						sendSkyAbove(player, light, pos, max);
					}
				}
			}
		}
	}

	private static VerticalExtent extentOf(ServerLevel level) {
		return VerticalExtent.ofSections(level.getMinSectionY(), level.getMaxSectionY());
	}

	private static boolean hasAnything(LevelChunk chunk, LevelLightEngine light, long sectionY) {
		if (chunk.getLoadedCube(sectionY) != null) {
			return true;
		}
		SectionPos sectionPos = SectionPos.of(chunk.getPos(), sectionY);
		return light.getLayerListener(LightLayer.SKY).getDataLayerData(sectionPos) != null
				|| light.getLayerListener(LightLayer.BLOCK).getDataLayerData(sectionPos) != null;
	}

	/** Cube {@code sectionY} of {@code chunk} as a payload: its section if it is in memory, and its light; {@code null} if it has neither. */
	private static CubePayloads.Cube cubePayload(LevelChunk chunk, LevelLightEngine light, long sectionY) {
		return cubePayload(chunk, light, sectionY, chunk.getBlockEntities().values());
	}

	/** {@link #cubePayload(LevelChunk, LevelLightEngine, long)} with {@code candidates}, block entities that include the cube's. */
	private static CubePayloads.Cube cubePayload(LevelChunk chunk, LevelLightEngine light, long sectionY, java.util.Collection<BlockEntity> candidates) {
		ChunkPos pos = chunk.getPos();
		SectionPos sectionPos = SectionPos.of(pos, sectionY);
		byte[] none = new byte[0];
		DataLayer skyLayer = light.getLayerListener(LightLayer.SKY).getDataLayerData(sectionPos);
		DataLayer blockLayer = light.getLayerListener(LightLayer.BLOCK).getDataLayerData(sectionPos);
		CubePayloads.LightData lightData = new CubePayloads.LightData(state(skyLayer), bytes(skyLayer, none), state(blockLayer), bytes(blockLayer, none));
		LevelChunkSection section = chunk.getLoadedCube(sectionY);
		if (section == null) {
			return lightData.isNone() ? null : new CubePayloads.Cube(pos.x(), sectionY, pos.z(), false, none, List.of(), lightData);
		}
		byte[] bytes = new byte[section.getSerializedSize()];
		FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.wrappedBuffer(bytes));
		buffer.writerIndex(0);
		section.write(buffer);
		if (buffer.writerIndex() != bytes.length) {
			throw new IllegalStateException("cube " + sectionPos + " wrote " + buffer.writerIndex() + " bytes, not " + bytes.length);
		}
		List<CubePayloads.BlockEntityData> blockEntities = new ArrayList<>();
		for (BlockEntity blockEntity : candidates) {
			BlockPos blockPos = blockEntity.getBlockPos();
			if (SectionPos.blockToSectionCoord(blockPos.getY()) == sectionY) {
				CompoundTag tag = blockEntity.getUpdateTag(chunk.getLevel().registryAccess());
				blockEntities.add(new CubePayloads.BlockEntityData(blockPos.immutable(), blockEntity.getType(), tag.isEmpty() ? Optional.empty() : Optional.of(tag)));
			}
		}
		return new CubePayloads.Cube(pos.x(), sectionY, pos.z(), true, bytes, blockEntities, lightData);
	}

	private static byte changedState(DataLayer layer) {
		return layer == null ? CubePayloads.LIGHT_REMOVED : state(layer);
	}

	private static byte state(DataLayer layer) {
		return layer == null ? CubePayloads.LIGHT_ABSENT : layer.isEmpty() ? CubePayloads.LIGHT_EMPTY : CubePayloads.LIGHT_DATA;
	}

	private static byte[] bytes(DataLayer layer, byte[] none) {
		return layer == null || layer.isEmpty() ? none : layer.copy().getData();
	}
}
