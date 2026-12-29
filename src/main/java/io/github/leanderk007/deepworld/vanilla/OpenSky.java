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

import java.lang.ref.WeakReference;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.SpawnPlacementType;
import net.minecraft.world.entity.SpawnPlacementTypes;
import net.minecraft.world.entity.SpawnPlacements;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * Leaves out natural spawning attempts that cannot succeed because they are in the open sky.
 *
 * <p>Every cube has an attempt of its own (everything-cubic step 24, Q7), and in most cubes above the ground there is
 * nothing but air for the whole attempt: it stays at one Y, and a mob needs a block below it, or water or lava. Finding
 * that out vanilla's way takes the biome and the mobs of each place, which was most of a tick on a slow processor. Once
 * a data pack or another mod lists a mob that may spawn in air, no attempt is left out.
 *
 * <p>Server thread only, like vanilla's spawning. What it knows of the columns holds for one tick.
 */
public final class OpenSky {

	/**
	 * How many columns around the attempt's own are looked at. Each mob of a group is at most 5 blocks from the one
	 * before, so it takes seven in a line, each as far as possible, to get past them.
	 */
	private static final int COLUMNS = 2;

	/** Vanilla's mobs without a placement rule. Their spawn rules ask for a block below them all the same. */
	private static final Set<EntityType<?>> ON_A_BLOCK_BY_RULE = Set.of(EntityTypes.EVOKER, EntityTypes.FOX, EntityTypes.ILLUSIONER, EntityTypes.PANDA,
			EntityTypes.PHANTOM, EntityTypes.SHULKER, EntityTypes.TRADER_LLAMA, EntityTypes.VEX, EntityTypes.VINDICATOR, EntityTypes.WARDEN);

	/** Every mob that a list of natural spawns has ever named ({@code SpawnerDataMixin}). Any thread. */
	public static final Set<EntityType<?>> LISTED = ConcurrentHashMap.newKeySet();

	/** How many mobs were {@link #LISTED} when {@link #noneInAir} was worked out. */
	private static int listed = -1;
	private static boolean noneInAir;

	private static WeakReference<ServerLevel> level = new WeakReference<>(null);
	private static int tick;
	/** The Y of the top of each column's highest loaded cube that is not all air. */
	private static final Long2LongOpenHashMap TOPS = new Long2LongOpenHashMap();
	/** The highest of {@link #TOPS} around each column. */
	private static final Long2LongOpenHashMap TOPS_AROUND = new Long2LongOpenHashMap();

	private OpenSky() {
	}

	/** Whether no mob can come of an attempt that starts at {@code start}, as there is only air. */
	public static boolean nothingSpawns(ServerLevel in, BlockPos start) {
		if (listed != LISTED.size()) {
			listed = LISTED.size();
			noneInAir = LISTED.stream().allMatch(OpenSky::neverInAir);
		}
		if (!noneInAir) {
			return false;
		}
		if (level.get() != in || tick != in.getServer().getTickCount()) {
			level = new WeakReference<>(in);
			tick = in.getServer().getTickCount();
			TOPS.clear();
			TOPS_AROUND.clear();
		}
		// The block below the mob counts too.
		return start.getY() - 1 > topAround(in, SectionPos.blockToSectionCoord(start.getX()), SectionPos.blockToSectionCoord(start.getZ()));
	}

	private static long topAround(ServerLevel in, long chunkX, long chunkZ) {
		long key = ChunkPos.pack(chunkX, chunkZ);
		if (TOPS_AROUND.containsKey(key)) {
			return TOPS_AROUND.get(key);
		}
		long top = Long.MIN_VALUE;
		for (int x = -COLUMNS; x <= COLUMNS; x++) {
			for (int z = -COLUMNS; z <= COLUMNS; z++) {
				top = Math.max(top, top(in, chunkX + x, chunkZ + z));
			}
		}
		TOPS_AROUND.put(key, top);
		return top;
	}

	private static long top(ServerLevel in, long chunkX, long chunkZ) {
		long key = ChunkPos.pack(chunkX, chunkZ);
		if (TOPS.containsKey(key)) {
			return TOPS.get(key);
		}
		// Nothing spawns in a column that is not loaded.
		ChunkAccess chunk = in.getChunkSource().getChunkNow(chunkX, chunkZ);
		long top = chunk == null ? Long.MIN_VALUE : top(chunk);
		TOPS.put(key, top);
		return top;
	}

	/** The Y of the top of {@code chunk}'s highest loaded cube that is not all air; {@link Long#MIN_VALUE}: there is none. */
	static long top(ChunkAccess chunk) {
		long[] ys = chunk.getLoadedCubeYs();
		for (int i = ys.length - 1; i >= 0; i--) {
			LevelChunkSection cube = chunk.getLoadedCube(ys[i]);
			if (cube != null && !cube.hasOnlyAir()) {
				return SectionPos.sectionToBlockCoord(ys[i]) + 15;
			}
		}
		return Long.MIN_VALUE;
	}

	/** Whether {@code type} needs a block below it, water or lava to spawn. */
	static boolean neverInAir(EntityType<?> type) {
		SpawnPlacementType placement = SpawnPlacements.getPlacementType(type);
		return placement == SpawnPlacementTypes.ON_GROUND || placement == SpawnPlacementTypes.IN_WATER || placement == SpawnPlacementTypes.IN_LAVA
				|| ON_A_BLOCK_BY_RULE.contains(type);
	}
}
