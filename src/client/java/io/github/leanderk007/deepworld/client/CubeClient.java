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

import java.util.ArrayList;
import java.util.List;

import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import org.jspecify.annotations.Nullable;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.SectionPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.lighting.LevelLightEngine;

import io.github.leanderk007.deepworld.client.mixin.ClientPacketListenerAccessor;
import io.github.leanderk007.deepworld.core.network.CubeView;
import io.github.leanderk007.deepworld.vanilla.cube.CubePayloads;

/**
 * The client's half of cubes on the network (Step 1.6; the server's is {@code CubeSync}): takes each
 * cube the server sends into the 2D view of its X/Z, with its block entities, light and biomes, takes
 * changed light and each X/Z's 2D data ({@code deepworld:surface}), and forgets the cubes that left
 * the view the server announced and the X/Zs it no longer holds a cube at ({@code deepworld:cube_forget}).
 *
 * <p>everything-cubic step 20 (Q2, Q8, Q9): the client holds cubes. An X/Z's view (a {@code LevelChunk}
 * without an array) starts with the first cube or surface the server sends for it and ends with its forget;
 * Fabric's {@code ClientChunkEvents} fire with both. No vanilla column or forget packet is involved.
 *
 * <p>Everything here runs on the client thread (Fabric hands play payloads to it); light is applied
 * through the level's light update queue, as vanilla applies a chunk packet's light.
 */
public final class CubeClient {

	private CubeClient() {
	}

	public static void register() {
		ClientPlayNetworking.registerGlobalReceiver(CubePayloads.Cube.TYPE, (payload, context) -> takeCube(context.client(), payload));
		ClientPlayNetworking.registerGlobalReceiver(CubePayloads.Light.TYPE, (payload, context) -> takeLight(context.client(), payload));
		ClientPlayNetworking.registerGlobalReceiver(CubePayloads.View.TYPE, (payload, context) -> takeView(context.client(), payload));
		ClientPlayNetworking.registerGlobalReceiver(CubePayloads.Surface.TYPE, (payload, context) -> takeSurface(context.client(), payload));
		ClientPlayNetworking.registerGlobalReceiver(CubePayloads.Forget.TYPE, (payload, context) -> takeForget(context.client(), payload));
	}

	private static void takeCube(Minecraft client, CubePayloads.Cube payload) {
		ClientLevel level = client.level;
		if (level == null) {
			return;
		}
		ClientChunkCache chunks = level.getChunkSource();
		long x = payload.chunkX();
		long z = payload.chunkZ();
		long sectionY = payload.sectionY();
		if (startView(client, level, x, z) == null) {
			return; // outside the client's range of columns
		}

		boolean empty = true;
		if (payload.hasSection()) {
			LevelChunk chunk = chunks.replaceCubeWithPacketData(x, sectionY, z, new FriendlyByteBuf(Unpooled.wrappedBuffer(payload.section())));
			if (chunk == null) {
				return; // outside the extent
			}
			for (CubePayloads.BlockEntityData blockEntity : payload.blockEntities()) {
				chunk.loadBlockEntityFromPacket(blockEntity.pos(), blockEntity.type(), blockEntity.tag().orElse(null));
			}
			LevelChunkSection section = chunk.getLoadedCube(sectionY);
			empty = section == null || section.hasOnlyAir();
		} else if (!inLightRange(level, sectionY)) {
			return;
		}
		boolean hasSection = payload.hasSection();
		boolean sectionEmpty = empty;
		SectionPos sectionPos = SectionPos.of(x, sectionY, z);
		level.queueLightUpdate(() -> {
			LevelLightEngine light = level.getChunkSource().getLightEngine();
			applyLight(light, sectionPos, payload.light());
			if (hasSection) {
				light.updateSectionStatus(sectionPos, sectionEmpty);
			}
			level.setSectionDirtyWithNeighbors(x, sectionPos.y(), z);
		});
	}

	private static void takeLight(Minecraft client, CubePayloads.Light payload) {
		ClientLevel level = client.level;
		if (level == null || level.getChunkSource().getHeldChunk(payload.chunkX(), payload.chunkZ()) == null
				|| !inLightRange(level, payload.sectionY())) {
			return;
		}
		SectionPos sectionPos = SectionPos.of(payload.chunkX(), payload.sectionY(), payload.chunkZ());
		level.queueLightUpdate(() -> {
			applyLight(level.getChunkSource().getLightEngine(), sectionPos, payload.light());
			level.setSectionDirtyWithNeighbors(sectionPos.x(), sectionPos.y(), sectionPos.z());
		});
	}

	/**
	 * Whether a section Y from the server lies where the light engine keeps sections. The sections with blocks are
	 * refused outside the level by the chunk; light alone is refused here, so a server cannot make the client number
	 * section regions beyond the level (the table of packed positions is never emptied).
	 */
	private static boolean inLightRange(ClientLevel level, long sectionY) {
		LevelLightEngine light = level.getChunkSource().getLightEngine();
		return sectionY >= light.getMinLightSection() && sectionY < light.getMaxLightSection();
	}

	private static void applyLight(LevelLightEngine light, SectionPos sectionPos, CubePayloads.LightData data) {
		applyLayer(light, LightLayer.SKY, sectionPos, data.skyState(), data.sky());
		applyLayer(light, LightLayer.BLOCK, sectionPos, data.blockState(), data.block());
	}

	private static void applyLayer(LevelLightEngine light, LightLayer layer, SectionPos sectionPos, byte state, byte[] data) {
		// The client holds a layer exactly where the server does (Goal 4): the section is pinned, whatever its neighbours.
		if (state == CubePayloads.LIGHT_DATA) {
			// A copy: over a memory connection the array is the payload's own.
			light.queueSectionData(layer, sectionPos, new DataLayer(data.clone()));
			light.pinSection(layer, sectionPos, true);
		} else if (state == CubePayloads.LIGHT_EMPTY) {
			light.queueSectionData(layer, sectionPos, new DataLayer());
			light.pinSection(layer, sectionPos, true);
		} else if (state == CubePayloads.LIGHT_REMOVED) {
			light.queueSectionData(layer, sectionPos, null);
			light.pinSection(layer, sectionPos, false);
		}
	}

	/** The server's view of cubes for this player changed: every held cube outside it is forgotten, with its light. */
	private static void takeView(Minecraft client, CubePayloads.View view) {
		ClientLevel level = client.level;
		if (level == null) {
			return;
		}
		ClientChunkCache chunks = level.getChunkSource();
		LevelLightEngine light = chunks.getLightEngine();
		List<SectionPos> left = new ArrayList<>();
		LongOpenHashSet keptLight = new LongOpenHashSet();
		chunks.forEachHeldChunk(chunk -> {
			ChunkPos pos = chunk.getPos();
			// Every cube the view holds, the band's as any other (everything-cubic step 20).
			for (long sectionY : chunk.getLoadedCubeYs()) {
				if (!CubeView.contains(view.centreY(), view.verticalDistance(), sectionY)) {
					left.add(SectionPos.of(pos, sectionY));
				}
			}
			// Light sections, lowest first. The lowest one above the view that holds sky light keeps its light (not its
			// blocks): what lies below it and holds no light of its own takes its sky light from that section's lowest
			// layer (Goal 4), the section the server names.
			boolean keptOneAbove = false;
			for (long sectionY : light.getLightSectionYsInColumn(pos)) {
				if (CubeView.contains(view.centreY(), view.verticalDistance(), sectionY)) {
					continue;
				}
				if (!keptOneAbove && sectionY > CubeView.max(view.centreY(), view.verticalDistance())
						&& light.getLayerListener(LightLayer.SKY).getDataLayerData(SectionPos.of(pos, sectionY)) != null) {
					keptOneAbove = true;
					keptLight.add(SectionPos.asLong(pos.x(), sectionY, pos.z()));
				}
				left.add(SectionPos.of(pos, sectionY));
			}
		});
		if (left.isEmpty()) {
			return;
		}
		for (SectionPos sectionPos : left) {
			chunks.dropCube(sectionPos.x(), sectionPos.y(), sectionPos.z());
		}
		level.queueLightUpdate(() -> {
			for (SectionPos sectionPos : left) {
				if (!keptLight.contains(sectionPos.asLong())) {
					for (LightLayer layer : LightLayer.values()) {
						light.queueSectionData(layer, sectionPos, null);
						light.pinSection(layer, sectionPos, false);
					}
				}
				light.updateSectionStatus(sectionPos, true);
				level.setSectionDirtyWithNeighbors(sectionPos.x(), sectionPos.y(), sectionPos.z());
			}
		});
	}

	/**
	 * An X/Z's 2D data (Q8): starts the X/Z's view if the client holds none there yet, and sets the heightmaps the client uses
	 * (rain, snow, lightning) and the sky light sources as the server has them (Goal 4: the client never works the sources
	 * out itself).
	 */
	private static void takeSurface(Minecraft client, CubePayloads.Surface payload) {
		ClientLevel level = client.level;
		if (level == null) {
			return;
		}
		LevelChunk chunk = startView(client, level, payload.chunkX(), payload.chunkZ());
		if (chunk == null) {
			return; // outside the client's range of columns
		}
		// A copy: over a memory connection the arrays are the payload's own.
		payload.heightmaps().forEach((type, data) -> chunk.setHeightmap(type, data.clone()));
		chunk.getSkyLightSources().setLowestSourceYs(payload.lowestSourceYs());
	}

	/**
	 * The view at an X/Z, started now if the client holds none there (Q2): an empty {@code LevelChunk} whose light is switched
	 * on as vanilla's column handler does (each cube brings its own light), with Fabric's chunk load event (Q9).
	 *
	 * @return the view, or {@code null} outside the client's range of columns
	 */
	private static @Nullable LevelChunk startView(Minecraft client, ClientLevel level, long x, long z) {
		ClientChunkCache chunks = level.getChunkSource();
		LevelChunk held = chunks.getHeldChunk(x, z);
		ClientPacketListener connection = client.getConnection();
		if (held != null || connection == null) {
			return held;
		}
		LevelChunk chunk = chunks.getOrStartView(x, z);
		if (chunk == null) {
			return null;
		}
		ChunkPos pos = chunk.getPos();
		level.queueLightUpdate(() -> {
			level.getChunkSource().getLightEngine().setLightEnabled(pos, true);
			LevelChunk view = level.getChunkSource().getHeldChunk(x, z);
			if (view != null) {
				((ClientPacketListenerAccessor)connection).deepworld$enableChunkLight(view, x, z);
			}
		});
		ClientChunkEvents.CHUNK_LOAD.invoker().onChunkLoad(level, chunk);
		return chunk;
	}

	/**
	 * The player's view holds no cube at an X/Z any more (Q8): the X/Z's view goes, with every cube and all light there, as
	 * vanilla's forget handler drops a column; Fabric's chunk unload event fires first (Q9).
	 */
	private static void takeForget(Minecraft client, CubePayloads.Forget payload) {
		ClientLevel level = client.level;
		ClientPacketListener connection = client.getConnection();
		if (level == null || connection == null) {
			return;
		}
		ChunkPos pos = new ChunkPos(payload.chunkX(), payload.chunkZ());
		ClientChunkCache chunks = level.getChunkSource();
		LevelChunk chunk = chunks.getHeldChunk(pos.x(), pos.z());
		if (chunk != null) {
			ClientChunkEvents.CHUNK_UNLOAD.invoker().onChunkUnload(level, chunk);
			chunks.drop(pos);
		}
		((ClientPacketListenerAccessor)connection).deepworld$debugSubscriber().dropChunk(pos);
		level.queueLightUpdate(() -> {
			LevelLightEngine light = level.getChunkSource().getLightEngine();
			light.setLightEnabled(pos, false);
			// Only the sections the light engine holds anything for at this X/Z, not the whole extent; unpinned, as takeView
			// lets them go, so no section state stays behind.
			long[] lightSectionYs = light.getLightSectionYsInColumn(pos);
			for (long sectionY : lightSectionYs) {
				SectionPos sectionPos = SectionPos.of(pos, sectionY);
				for (LightLayer layer : LightLayer.values()) {
					light.queueSectionData(layer, sectionPos, null);
					light.pinSection(layer, sectionPos, false);
				}
			}
			for (long sectionY : lightSectionYs) {
				light.updateSectionStatus(SectionPos.of(pos, sectionY), true);
			}
		});
	}
}
