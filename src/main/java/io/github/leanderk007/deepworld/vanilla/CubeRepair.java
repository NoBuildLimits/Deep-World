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
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.Codec;

import org.slf4j.Logger;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.shorts.ShortList;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.ShortTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.WorldGenContext;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.ticks.SavedTick;

import io.github.leanderk007.deepworld.core.world.GenerationJobs;
import io.github.leanderk007.deepworld.core.world.VerticalExtent;

/**
 * Repairs a generated X/Z whose storage lost cubes (everything-cubic step 13, Q1): every cube of the generated range of
 * a generated X/Z was installed, so one missing there (a lost or damaged file) is made again by the X/Z's generation job,
 * and installed only where no cube exists ({@link GenerationJobs#installs}): a stored cube is never overwritten.
 *
 * <p>Reading a generated X/Z for a chunk load notes its missing cubes in the chunk tag ({@link #MISSING_CUBES},
 * {@link ChunkStorageBridge#read}); {@link #repair} then runs the job and adds what it made of those cubes to the tag
 * before vanilla reads it: blocks, biomes, light, block entities, ticks and post-processing marks. The chunk is then
 * written whole at its next save. The job's mobs are not added: entities are stored on their own, per cube, and may
 * still be there. The job's other cubes are dropped.
 */
public final class CubeRepair {

	/** Where a read chunk tag notes the cubes of its generated range that are missing from storage; never stored. */
	static final String MISSING_CUBES = "deepworld:missing_cubes";
	/** ChunkMap's own mark of a chunk tag to be written whole at its next save (Step 1.3). */
	private static final String WRITE_WHOLE = "deepworld:upgraded";
	private static final Logger LOGGER = LogUtils.getLogger();
	private static final Codec<List<SavedTick<Block>>> BLOCK_TICKS = SavedTick.codec(BuiltInRegistries.BLOCK.byNameCodec()).listOf();
	private static final Codec<List<SavedTick<Fluid>>> FLUID_TICKS = SavedTick.codec(BuiltInRegistries.FLUID.byNameCodec()).listOf();

	private CubeRepair() {
	}

	/**
	 * The cubes of {@code generatedRange} that a job installs at a generated X/Z whose stored cubes are {@code storedYs}:
	 * those not stored, ascending.
	 */
	static long[] missingCubes(VerticalExtent generatedRange, long[] storedYs) {
		long[] stored = storedYs.clone();
		Arrays.sort(stored);
		LongArrayList missing = new LongArrayList();
		for (long y = generatedRange.minSectionY(); y <= generatedRange.maxSectionY(); y++) {
			if (GenerationJobs.installs(y, generatedRange, Arrays.binarySearch(stored, y) >= 0)) {
				missing.add(y);
			}
		}
		return missing.toLongArray();
	}

	/**
	 * {@code read}, a chunk tag read for X/Z {@code pos}'s chunk load, with its missing cubes made by the X/Z's job, or as
	 * read if none is missing. If the job fails, the tag is handed on as read (its missing cubes empty, as before), never
	 * as no chunk, which would generate the X/Z again over its stored cubes.
	 */
	public static CompletableFuture<Optional<CompoundTag>> repair(WorldGenContext context, ChunkPos pos, Optional<CompoundTag> read) {
		if (read.isEmpty() || !read.get().contains(MISSING_CUBES)) {
			return CompletableFuture.completedFuture(read);
		}
		CompoundTag tag = read.get();
		long[] missing = tag.getLongArray(MISSING_CUBES).orElse(new long[0]);
		tag.remove(MISSING_CUBES);
		if (missing.length == 0) {
			return CompletableFuture.completedFuture(read);
		}
		return GenerationJob.runForRepair(context, pos).handle((result, error) -> {
			if (error != null) {
				LOGGER.error("DeepWorld: cubes {} of X/Z {}, {} are missing from storage and could not be generated again; they stay empty",
						Arrays.toString(missing), pos.x(), pos.z(), error);
				return read;
			}
			// The job's thread: the result is this repair's alone.
			install(tag, missing, result, context.level().palettedContainerFactory(), context.level().registryAccess(), context.level().getGameTime());
			LOGGER.warn("DeepWorld: cubes {} of X/Z {}, {} were missing from storage; generated again", Arrays.toString(missing), pos.x(), pos.z());
			return read;
		});
	}

	/** Adds the cubes {@code missing} of the job's {@code result} to {@code tag}, and marks it to be written whole. */
	static void install(CompoundTag tag, long[] missing, GenerationJob.Result result, PalettedContainerFactory containers,
			net.minecraft.core.HolderLookup.Provider registries, long gameTime) {
		ProtoChunk chunk = result.chunk();
		long[] sorted = missing.clone();
		Arrays.sort(sorted);
		ListTag sections = tag.getListOrEmpty("sections");
		for (long y : sorted) {
			LevelChunkSection cube = chunk.getLoadedCube(y);
			if (cube == null) {
				continue;
			}
			CompoundTag section = new CompoundTag();
			section.store("block_states", containers.blockStatesContainerCodec(), cube.getStates());
			section.store("biomes", containers.biomeContainerCodec(), cube.getBiomes());
			DataLayer blockLight = result.blockLight().get(y);
			DataLayer skyLight = result.skyLight().get(y);
			if (blockLight != null) {
				section.putByteArray("BlockLight", blockLight.getData());
			}
			if (skyLight != null) {
				section.putByteArray("SkyLight", skyLight.getData());
			}
			if (y == (byte) y) {
				section.putByte("Y", (byte) y);
			} else {
				section.putLong("Y", y);
			}
			sections.add(section);
		}
		tag.put("sections", sections);

		ListTag blockEntities = tag.getListOrEmpty("block_entities");
		for (BlockPos blockPos : chunk.getBlockEntitiesPos()) {
			if (in(sorted, blockPos)) {
				CompoundTag blockEntity = chunk.getBlockEntityNbtForSaving(blockPos, registries);
				if (blockEntity != null) {
					blockEntities.add(blockEntity);
				}
			}
		}
		tag.put("block_entities", blockEntities);

		var ticks = chunk.getTicksForSerialization(gameTime);
		addTicks(tag, "block_ticks", BLOCK_TICKS, ticks.blocks().stream().filter(tick -> in(sorted, tick.pos())).toList());
		addTicks(tag, "fluid_ticks", FLUID_TICKS, ticks.fluids().stream().filter(tick -> in(sorted, tick.pos())).toList());

		// Post-processing marks by section index from the tag's lowest section (yPos), as vanilla stores them.
		ListTag postProcessing = tag.getListOrEmpty("PostProcessing");
		long lowest = tag.getIntOr("yPos", 0);
		ShortList[] marks = chunk.getPostProcessing();
		for (long y : sorted) {
			int jobIndex = chunk.getSectionIndexFromSectionY(y);
			long index = y - lowest;
			if (jobIndex < 0 || jobIndex >= marks.length || marks[jobIndex] == null || marks[jobIndex].isEmpty()
					|| index < 0 || index >= postProcessing.size()) {
				continue;
			}
			ListTag shorts = new ListTag();
			for (int i = 0; i < marks[jobIndex].size(); i++) {
				shorts.add(ShortTag.valueOf(marks[jobIndex].getShort(i)));
			}
			postProcessing.set((int) index, shorts);
		}
		tag.putBoolean(WRITE_WHOLE, true);
	}

	private static <T> void addTicks(CompoundTag tag, String key, Codec<List<SavedTick<T>>> codec, List<SavedTick<T>> added) {
		if (added.isEmpty()) {
			return;
		}
		ListTag list = tag.getListOrEmpty(key);
		Tag encoded = codec.encodeStart(NbtOps.INSTANCE, added).getOrThrow();
		list.addAll((ListTag) encoded);
		tag.put(key, list);
	}

	private static boolean in(long[] sortedCubeYs, BlockPos pos) {
		return Arrays.binarySearch(sortedCubeYs, SectionPos.blockToSectionCoord(pos.getY())) >= 0;
	}
}
