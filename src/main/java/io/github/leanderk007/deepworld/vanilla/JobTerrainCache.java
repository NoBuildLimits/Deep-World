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

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import io.netty.buffer.Unpooled;

import it.unimi.dsi.fastutil.shorts.ShortArrayList;
import it.unimi.dsi.fastutil.shorts.ShortList;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.ticks.ProtoChunkTicks;

import io.github.leanderk007.deepworld.core.storage.ColumnKey;

/**
 * Biomes and terrain shared between the generation jobs of one dimension (everything-cubic step 13, Q12), as copies.
 *
 * <p>Each job builds biomes for the 7×7 X/Zs around its target and terrain for the 5×5; neighbouring jobs need most of
 * the same X/Zs. Up to {@link ChunkStatus#TERRAIN} an X/Z's proto data depends on the seed and its position alone
 * ({@code GenerationJobs}' "Identical worlds"): it reads only the seed, the structure starts and references of the 2D
 * store and the biomes of its own job, never a chunk of the running world. So a job that finds an X/Z here takes a copy
 * of it instead of building it again, and the result is the same. Only proto data at exactly {@link ChunkStatus#BIOMES}
 * or {@link ChunkStatus#TERRAIN} is kept, taken right after the job's own step ran there; nothing from
 * {@link ChunkStatus#FEATURES} on, which belongs to one job.
 *
 * <p>Never stored, never ticketed, never resident in the world: a cache entry is a private copy that is only read, and
 * every job gets its own copy of it ({@link #copy}). Structure starts and references are not kept: the job sets them
 * afresh from the 2D store, as it does for X/Zs it builds itself.
 *
 * <p>PERF, 1 GB: bounded by {@link #BUDGET_BYTES}, the estimated size of what it holds (palette data, heightmaps and a
 * fixed amount per section); least recently used entries leave first. 32 MiB holds about 500 overworld X/Zs of terrain,
 * the terrain of the rings of X/Zs jobs work on while a player's area 12 X/Zs out is generated nearest-first.
 *
 * <p>With the system property {@code deepworld.verifyTerrainCache=true} the cache is only written, never read: every
 * job builds its biomes and terrain itself, and each X/Z it builds that the cache holds already must match the cached
 * copy exactly ({@link #fingerprint}), or the job fails. This is the check that cached and uncached jobs give the same
 * proto data.
 *
 * <p>Thread-safe; called on generation job threads, off the main thread. Copies are made under the entry's own lock.
 */
public final class JobTerrainCache {

	/** The most the cache holds, in estimated bytes. */
	static final long BUDGET_BYTES = 32L << 20;
	/** What a section costs beyond its palette data (its objects), in the estimate. */
	private static final int SECTION_OVERHEAD = 512;
	/** What an entry costs beyond its sections (the proto-chunk and its maps), in the estimate. */
	private static final int ENTRY_OVERHEAD = 4096;
	private static final boolean VERIFY = Boolean.getBoolean("deepworld.verifyTerrainCache");

	private record Key(long x, long z, ChunkStatus stage) {
	}

	private record Entry(ProtoChunk master, long bytes) {
	}

	private final LevelHeightAccessor level;
	private final PalettedContainerFactory containerFactory;
	private final long budget;
	private final boolean verify;
	/** Guarded by itself; least recently used first. */
	private final LinkedHashMap<Key, Entry> entries = new LinkedHashMap<>(256, 0.75f, true);
	/** Guarded by {@link #entries}. */
	private long bytes;

	/** The cache of a dimension whose proto-chunks are made with {@code level} and {@code containerFactory}. */
	public JobTerrainCache(LevelHeightAccessor level, PalettedContainerFactory containerFactory) {
		this(level, containerFactory, BUDGET_BYTES, VERIFY);
	}

	JobTerrainCache(LevelHeightAccessor level, PalettedContainerFactory containerFactory, long budget, boolean verify) {
		this.level = level;
		this.containerFactory = containerFactory;
		this.budget = budget;
		this.verify = verify;
	}

	/**
	 * A new copy of X/Z {@code key}'s proto data at {@code stage} ({@link ChunkStatus#NOISE_BIOMES} or
	 * {@link ChunkStatus#TERRAIN}), without structure starts or references, or {@code null} if the cache has none (or only
	 * verifies).
	 */
	public @Nullable ProtoChunk take(ColumnKey key, ChunkStatus stage) {
		if (verify) {
			return null;
		}
		Entry entry;
		synchronized (entries) {
			entry = entries.get(new Key(key.cx(), key.cz(), stage));
		}
		if (entry == null) {
			return null;
		}
		synchronized (entry.master()) {
			return copy(entry.master(), level, containerFactory);
		}
	}

	/**
	 * Keeps a copy of {@code chunk}, X/Z {@code key}'s proto data right after a job ran {@code stage} there, unless it holds
	 * something a copy would not carry (see {@link #copy}). When verifying, checks it against the copy kept already.
	 *
	 * @throws IllegalStateException when verifying, if the cached copy differs
	 */
	public void offer(ColumnKey key, ChunkStatus stage, ProtoChunk chunk) {
		if (chunk.getPersistedStatus() != stage) {
			throw new IllegalArgumentException("proto data of " + key + " at " + chunk.getPersistedStatus() + " offered as " + stage);
		}
		Key cacheKey = new Key(key.cx(), key.cz(), stage);
		Entry known;
		synchronized (entries) {
			known = entries.get(cacheKey);
		}
		if (known != null) {
			if (verify) {
				byte[] cached;
				synchronized (known.master()) {
					cached = fingerprint(known.master());
				}
				if (!Arrays.equals(cached, fingerprint(chunk))) {
					throw new IllegalStateException("DeepWorld: the " + stage + " proto data of X/Z " + key + " differs between two generation jobs");
				}
			}
			return;
		}
		ProtoChunk master = copy(chunk, level, containerFactory);
		if (master == null) {
			return;
		}
		long size = sizeOf(master);
		synchronized (entries) {
			if (entries.containsKey(cacheKey) || size > budget) {
				return;
			}
			entries.put(cacheKey, new Entry(master, size));
			bytes += size;
			var eldest = entries.values().iterator();
			while (bytes > budget && eldest.hasNext()) {
				bytes -= eldest.next().bytes();
				eldest.remove();
			}
		}
	}

	/** Estimated bytes held. */
	long bytes() {
		synchronized (entries) {
			return bytes;
		}
	}

	/** Entries held. */
	int size() {
		synchronized (entries) {
			return entries.size();
		}
	}

	/**
	 * A copy of the proto data of {@code source} that shares nothing with it but its noise biomes, which nothing changes once
	 * they are made: the sections of its dense window (blocks and biomes), heightmaps, post-processing marks, block and
	 * fluid ticks and status. Structure starts and references are left
	 * out. {@code null} for a chunk that holds what this does not copy: block entities, entities, blending or retrogen
	 * data, or a cube outside its dense window. Read-only on {@code source}.
	 *
	 * @param level           what the copy's height comes from, as for {@code source}
	 * @param containerFactory the copy's container factory, as for {@code source}
	 */
	static @Nullable ProtoChunk copy(ProtoChunk source, LevelHeightAccessor level, PalettedContainerFactory containerFactory) {
		if (!source.getBlockEntities().isEmpty() || !source.getBlockEntityNbts().isEmpty() || !source.getEntities().isEmpty()
				|| source.getBlendingData() != null || source.getRetroGen() != null) {
			return null;
		}
		// The dense window: the sections the job generates, lowest first.
		LevelChunkSection[] sections = source.getSections();
		long lowest = source.getSectionYFromSectionIndex(0);
		for (long sectionY : source.getLoadedCubeYs()) {
			if (sectionY < lowest || sectionY >= lowest + sections.length) {
				return null;
			}
		}
		LevelChunkSection[] copies = new LevelChunkSection[sections.length];
		for (int i = 0; i < sections.length; i++) {
			copies[i] = sections[i].copy();
		}
		ProtoChunkTicks<Block> blockTicks = ProtoChunkTicks.load(((ProtoChunkTicks<Block>) source.getBlockTicks()).scheduledTicks());
		ProtoChunkTicks<Fluid> fluidTicks = ProtoChunkTicks.load(((ProtoChunkTicks<Fluid>) source.getFluidTicks()).scheduledTicks());
		ProtoChunk copy = new ProtoChunk(source.getPos(), UpgradeData.EMPTY, copies, blockTicks, fluidTicks, level, containerFactory, null);
		copy.setPersistedStatus(source.getPersistedStatus());
		// The biomes of the X/Zs around it are blended with these, also once it has terrain.
		copy.setNoiseBiomeChunk(source.getNoiseBiomeChunk());
		for (Map.Entry<Heightmap.Types, Heightmap> heightmap : source.getHeightmaps()) {
			copy.getOrCreateHeightmapUnprimed(heightmap.getKey()).copySurfaceFrom(heightmap.getValue());
		}
		ShortList[] postProcessing = source.getPostProcessing();
		for (int i = 0; i < postProcessing.length; i++) {
			if (postProcessing[i] != null) {
				copy.addPackedPostProcess(new ShortArrayList(postProcessing[i]), i);
			}
		}
		copy.setLightCorrect(source.isLightCorrect());
		return copy;
	}

	/**
	 * Everything {@link #copy} carries of {@code chunk}, as bytes: equal for a chunk and its copy, and for two chunks
	 * whose proto data is the same. Sections in their network form, heightmaps as the stored surface index.
	 */
	static byte[] fingerprint(ProtoChunk chunk) {
		FriendlyByteBuf out = new FriendlyByteBuf(Unpooled.buffer());
		try {
			out.writeLong(chunk.getPos().x());
			out.writeLong(chunk.getPos().z());
			out.writeUtf(chunk.getPersistedStatus().getName());
			out.writeBoolean(chunk.isLightCorrect());
			LevelChunkSection[] sections = chunk.getSections();
			out.writeVarInt(sections.length);
			for (LevelChunkSection section : sections) {
				section.write(out);
			}
			for (int i = 0; i < sections.length; i++) {
				PalettedContainerRO<Holder<Biome>> noiseBiomes = noiseBiomes(chunk, i);
				out.writeBoolean(noiseBiomes != null);
				if (noiseBiomes != null) {
					noiseBiomes.write(out);
				}
			}
			out.writeByteArray(surfaceIndex(chunk));
			ShortList[] postProcessing = chunk.getPostProcessing();
			out.writeVarInt(postProcessing.length);
			for (ShortList marks : postProcessing) {
				out.writeVarInt(marks == null ? -1 : marks.size());
				if (marks != null) {
					for (int i = 0; i < marks.size(); i++) {
						out.writeShort(marks.getShort(i));
					}
				}
			}
			out.writeUtf(((ProtoChunkTicks<Block>) chunk.getBlockTicks()).scheduledTicks().toString(), Integer.MAX_VALUE);
			out.writeUtf(((ProtoChunkTicks<Fluid>) chunk.getFluidTicks()).scheduledTicks().toString(), Integer.MAX_VALUE);
			byte[] bytes = new byte[out.readableBytes()];
			out.readBytes(bytes);
			return bytes;
		} finally {
			out.release();
		}
	}

	private static long sizeOf(ProtoChunk chunk) {
		long size = ENTRY_OVERHEAD;
		LevelChunkSection[] sections = chunk.getSections();
		for (int i = 0; i < sections.length; i++) {
			PalettedContainerRO<Holder<Biome>> noiseBiomes = noiseBiomes(chunk, i);
			size += SECTION_OVERHEAD + sections[i].getSerializedSize() + (noiseBiomes == null ? 0 : noiseBiomes.getSerializedSize());
		}
		return size + surfaceIndex(chunk).length;
	}

	private static @Nullable PalettedContainerRO<Holder<Biome>> noiseBiomes(ProtoChunk chunk, int sectionIndex) {
		return chunk.getNoiseBiomeChunk() == null ? null : chunk.getNoiseBiomeChunk().getSection(chunk.getSectionYFromSectionIndex(sectionIndex));
	}

	/** The stored form of {@code chunk}'s surface index, every kind in one (everything-cubic step 15), from copies of its heightmaps. */
	private static byte[] surfaceIndex(ProtoChunk chunk) {
		Map<Heightmap.Types, io.github.leanderk007.deepworld.core.chunk.SurfaceTracker> byKind = new java.util.EnumMap<>(Heightmap.Types.class);
		for (Map.Entry<Heightmap.Types, Heightmap> heightmap : chunk.getHeightmaps()) {
			byKind.put(heightmap.getKey(), heightmap.getValue().copySurface());
		}
		return Heightmap.encodeIndex(byKind);
	}
}
