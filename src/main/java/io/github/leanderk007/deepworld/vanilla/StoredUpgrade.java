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

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import com.mojang.datafixers.DataFixer;
import com.mojang.logging.LogUtils;

import org.slf4j.Logger;

import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import net.minecraft.world.level.chunk.storage.SimpleRegionStorage;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.RandomState;

import io.github.leanderk007.deepworld.core.storage.DeepWorldStorageError;
import io.github.leanderk007.deepworld.core.world.VerticalExtent;

/**
 * Brings the chunk data an older game version stored up to the running one, with vanilla's own DataFixer.
 *
 * <p>In DeepWorld's storage the parts of an X/Z can come from different game versions: its 2D data is written with
 * every save, but a cube that is not in memory stays as stored. So each cube says which version wrote it
 * ({@link ChunkTagSplitter}) and is upgraded on its own, as is the X/Z's own tag.
 *
 * <p><b>Biomes.</b> Up to 26.3 a section stored one biome per 4×4×4 blocks and the game blended them for each block as
 * it asked; from 26.4 the biome of every block is stored. Vanilla's DataFixer only moves the old ones aside
 * ({@value #NOISE_BIOMES}) and marks the chunk unfinished, so that generation blends them once its neighbours are
 * loaded. A DeepWorld chunk is never unfinished, so the blending is done here at once, with vanilla's own
 * {@link BiomeManager}: every block keeps the biome it had. Blocks within two of a cube's side also depend on the biomes
 * beyond it; those come from the X/Z's cubes upgraded together, and otherwise from the generator.
 *
 * <p>One use, one thread; any thread.
 */
public final class StoredUpgrade {

	/** Where a chunk tag read from storage lists its cubes stored by an older game, each as {@link ChunkTagSplitter#spliceCube} gives it. Never stored. */
	static final String OLDER_CUBES = "deepworld:older_cubes";
	private static final Logger LOGGER = LogUtils.getLogger();
	private static final String DATA_VERSION = "DataVersion";
	private static final String CONTEXT = "__context";
	private static final String NOISE_BIOMES = "noise_biomes";
	private static final String BIOMES = "biomes";
	private static final String BLOCK_STATES = "block_states";
	private static final String SECTIONS = SerializableChunkData.SECTIONS_TAG;
	private static final String POST_PROCESSING = "PostProcessing";
	private static final String STRUCTURES = "structures";
	private static final String RETROGEN = "retrogen";
	private static final String Y_POS = "yPos";
	/** ChunkMap's own mark of a chunk tag to be written whole at its next save (Step 1.3). */
	private static final String WRITE_WHOLE = "deepworld:upgraded";

	private final DataFixer fixer;
	private final CompoundTag context;
	private final PalettedContainerFactory containers;
	private final Supplier<NoiseBiomeResolver> generatorBiomes;
	private final VerticalExtent generatedRange;
	private final long zoomSeed;
	private final int current = SharedConstants.getCurrentVersion().dataVersion().version();

	/**
	 * @param context         vanilla's DataFixer context of the dimension ({@code ChunkMap#getChunkDataFixContextTag})
	 * @param generatorBiomes the biomes the dimension's generator gives, one per 4×4×4 blocks; asked for only when needed
	 * @param generatedRange  the dimension's generated range: outside it, its lowest or highest biomes go on
	 */
	StoredUpgrade(DataFixer fixer, CompoundTag context, PalettedContainerFactory containers, Supplier<NoiseBiomeResolver> generatorBiomes,
			VerticalExtent generatedRange, long seed) {
		this.fixer = fixer;
		this.context = context;
		this.containers = containers;
		this.generatorBiomes = generatorBiomes;
		this.generatedRange = generatedRange;
		this.zoomSeed = BiomeManager.obfuscateSeed(seed);
	}

	/** For the stored data of {@code level}. */
	public static StoredUpgrade of(ServerLevel level) {
		ChunkGenerator generator = level.getChunkSource().getGenerator();
		return new StoredUpgrade(level.getServer().getFixerUpper(),
				ChunkMap.getChunkDataFixContextTag(level.dimension(), generator.getTypeNameForDataFixer()), level.palettedContainerFactory(),
				() -> generator.getBiomeSource().createCachingResolver(level.getChunkSource().randomState()), level.getGeneratedRange(), level.getSeed());
	}

	/** For a dimension whose level does not exist yet ({@link VanillaImport}). */
	static StoredUpgrade of(ResourceKey<Level> dimension, LevelStem stem, RegistryAccess registries, PalettedContainerFactory containers,
			DataFixer fixer, long seed) {
		ChunkGenerator generator = stem.generator();
		LevelHeightAccessor height = LevelHeightAccessor.create(stem.type().value().minY(), stem.type().value().height());
		return new StoredUpgrade(fixer, ChunkMap.getChunkDataFixContextTag(dimension, generator.getTypeNameForDataFixer()), containers,
				() -> generator.getBiomeSource().createCachingResolver(
						RandomState.createForGenerator(registries.lookupOrThrow(Registries.NOISE), seed, generator, height)),
				height.getGeneratedRange(), seed);
	}

	/**
	 * A chunk tag as {@link ChunkStorageBridge#read} gives it, in the running game's form: its own data and its cubes from
	 * {@link #OLDER_CUBES} upgraded, and marked to be written whole at its next save if anything was. {@code tag} is changed.
	 *
	 * @throws DeepWorldStorageError if a part cannot be upgraded; the chunk must then not be loaded
	 */
	public CompoundTag chunk(CompoundTag tag, long chunkX, long chunkZ) {
		ListTag older = tag.getListOrEmpty(OLDER_CUBES);
		tag.remove(OLDER_CUBES);
		boolean olderColumn = tag.getIntOr(DATA_VERSION, -1) < current;
		if (!olderColumn && older.isEmpty()) {
			return tag;
		}
		if (olderColumn) {
			// Its cubes that are of the running version already (a crash between a save's cubes and its 2D data) stay as they are.
			Map<String, Tag> lists = new HashMap<>();
			for (String key : ChunkTagSplitter.CUBE_LISTS) {
				Tag list = tag.get(key);
				if (list != null) {
					lists.put(key, list);
					tag.remove(key);
				}
			}
			tag = fix(tag, chunkX, chunkZ);
			lists.forEach(tag::put);
			ChunkStorageBridge.makeFull(tag);
		}
		List<CompoundTag> cubes = new ArrayList<>();
		List<CompoundTag> sections = new ArrayList<>();
		for (int i = 0; i < older.size(); i++) {
			CompoundTag cube = fix(older.getCompoundOrEmpty(i), chunkX, chunkZ);
			cubes.add(cube);
			cube.getListOrEmpty(SECTIONS).compoundStream().forEach(sections::add);
		}
		blendBiomes(sections, chunkX, chunkZ);
		for (CompoundTag cube : cubes) {
			merge(tag, cube);
		}
		tag.getList(SECTIONS).ifPresent(list -> {
			List<CompoundTag> sorted = new ArrayList<>(list.compoundStream().toList());
			sorted.sort(Comparator.comparingLong(section -> section.getLongOr("Y", 0L)));
			list.clear();
			list.addAll(sorted);
		});
		tag.putBoolean(WRITE_WHOLE, true);
		return tag;
	}

	/** Whether {@code cube}, one stored cube ({@link ChunkTagSplitter#spliceCube}), was stored by an older game. */
	public boolean isOlder(CompoundTag cube) {
		return cube.getIntOr(DATA_VERSION, -1) < current;
	}

	/**
	 * One stored cube ({@link ChunkTagSplitter#spliceCube}) in the running game's form; {@code cube} itself if it is.
	 *
	 * @throws DeepWorldStorageError if it cannot be upgraded, or a newer game stored it
	 */
	public CompoundTag cube(CompoundTag cube, long chunkX, long chunkZ) {
		int stored = cube.getIntOr(DATA_VERSION, -1);
		if (stored > current) {
			throw new DeepWorldStorageError("A cube of chunk " + chunkX + ", " + chunkZ + " was stored by a newer version of the game (data version "
					+ stored + ") than this one (" + current + "); it is not loaded");
		}
		if (stored == current) {
			return cube;
		}
		CompoundTag upgraded = fix(cube, chunkX, chunkZ);
		blendBiomes(upgraded.getListOrEmpty(SECTIONS).compoundStream().toList(), chunkX, chunkZ);
		return upgraded;
	}

	/**
	 * The {@code structures} tag of an X/Z's stored 2D data {@code part} in the running game's form.
	 *
	 * @throws IOException if a newer game stored it
	 */
	CompoundTag structures(CompoundTag part, long chunkX, long chunkZ) throws IOException {
		CompoundTag structures = part.getCompoundOrEmpty(STRUCTURES);
		int stored = part.getIntOr(DATA_VERSION, -1);
		if (stored > current) {
			throw new IOException("stored by a newer version of the game (data version " + stored + ") than this one (" + current + ")");
		}
		if (stored == current) {
			return structures;
		}
		CompoundTag alone = new CompoundTag();
		alone.putInt(DATA_VERSION, stored);
		alone.put(STRUCTURES, structures);
		return fix(alone, chunkX, chunkZ).getCompoundOrEmpty(STRUCTURES);
	}

	/**
	 * Finishes a vanilla chunk tag of the running version that is full but for its biomes, which vanilla's upgrade left
	 * to generation (see the class comment); any other tag stays as it is. {@code tag} is changed.
	 */
	void finishVanilla(CompoundTag tag, long chunkX, long chunkZ) {
		CompoundTag retrogen = tag.getCompound(RETROGEN).orElse(null);
		if (retrogen == null || retrogen.getBooleanOr("has_below_zero_retrogen", false)
				|| !ChunkTagSplitter.FULL_STATUS.equals(retrogen.getStringOr("target_status", ""))) {
			return;
		}
		ListTag missing = retrogen.getListOrEmpty("statuses_to_rerun");
		if (missing.size() != 1 || !"minecraft:biomes".equals(missing.getStringOr(0, ""))) {
			return;
		}
		blendBiomes(tag.getListOrEmpty(SECTIONS).compoundStream().toList(), chunkX, chunkZ);
		ChunkStorageBridge.makeFull(tag);
	}

	/** {@code tag}, a chunk tag or a part of one, through vanilla's DataFixer to the running version. */
	private CompoundTag fix(CompoundTag tag, long chunkX, long chunkZ) {
		int stored = tag.getIntOr(DATA_VERSION, -1);
		try {
			SimpleRegionStorage.injectDatafixingContext(tag, context);
			CompoundTag upgraded = DataFixTypes.CHUNK.update(fixer, tag, stored, current);
			upgraded.remove(CONTEXT);
			NbtUtils.addDataVersion(upgraded, current);
			return upgraded;
		} catch (RuntimeException e) {
			throw new DeepWorldStorageError("Could not upgrade the stored data of chunk " + chunkX + ", " + chunkZ + " from data version "
					+ stored + " to " + current, e);
		}
	}

	/** Puts the upgraded {@code cube} into the lists of {@code tag}, as {@link ChunkTagSplitter#splice} does with a cube of its own version. */
	private static void merge(CompoundTag tag, CompoundTag cube) {
		for (String key : ChunkTagSplitter.CUBE_LISTS) {
			ListTag part = cube.getListOrEmpty(key);
			if (key.equals(POST_PROCESSING)) {
				ListTag offsets = part.getListOrEmpty(0);
				if (!offsets.isEmpty()) {
					long index = (long) cube.getIntOr(Y_POS, 0) - tag.getIntOr(Y_POS, 0);
					ListTag marks = tag.getListOrEmpty(key);
					if (index < 0 || index >= marks.size()) {
						throw new DeepWorldStorageError("A stored cube has post-processing outside the column's list");
					}
					marks.set((int) index, offsets);
				}
			} else if (!part.isEmpty()) {
				tag.getList(key).orElseThrow(() -> new DeepWorldStorageError("The stored cubes hold '" + key + "' but the stored column has no such list"))
						.addAll(part);
			}
		}
	}

	/** Gives every block of {@code sections}, sections of one X/Z, the biome it had by their {@value #NOISE_BIOMES}. */
	private void blendBiomes(List<CompoundTag> sections, long chunkX, long chunkZ) {
		Map<Long, PalettedContainerRO<Holder<Biome>>> stored = new HashMap<>();
		for (CompoundTag section : sections) {
			long y = section.getLongOr("Y", 0L);
			section.getCompound(NOISE_BIOMES).ifPresent(tag -> stored.put(y, containers.noiseBiomeContainerCodec().parse(NbtOps.INSTANCE, tag)
					.promotePartial(message -> LOGGER.warn("Biomes of section {} of chunk {}, {}: {}", y, chunkX, chunkZ, message))
					.getOrThrow(message -> new DeepWorldStorageError("Could not read the biomes of section " + y + " of chunk " + chunkX + ", "
							+ chunkZ + ": " + message))));
		}
		if (stored.isEmpty()) {
			return;
		}
		NoiseBiomeResolver generated = generatorBiomes.get();
		long lowest = QuartPos.fromSection(generatedRange.minSectionY());
		long highest = QuartPos.fromSection(generatedRange.maxSectionY()) + 3;
		// An anonymous class, not a lambda, as in GenerationJob: the game jar's bridge for vanilla's int signature.
		NoiseBiomeResolver quarts = new NoiseBiomeResolver() {
			@Override
			public Holder<Biome> getNoiseBiome(long quartX, long quartY, long quartZ) {
				if (QuartPos.toSection(quartX) == chunkX && QuartPos.toSection(quartZ) == chunkZ) {
					PalettedContainerRO<Holder<Biome>> own = stored.get(QuartPos.toSection(quartY));
					if (own != null) {
						return own.get((int) (quartX & 3), (int) (quartY & 3), (int) (quartZ & 3));
					}
				}
				return generated.getNoiseBiome(quartX, Math.clamp(quartY, lowest, highest), quartZ);
			}
		};
		BiomeManager blended = new BiomeManager(quarts, zoomSeed);
		for (CompoundTag section : sections) {
			long y = section.getLongOr("Y", 0L);
			section.remove(NOISE_BIOMES);
			if (stored.containsKey(y) && section.contains(BLOCK_STATES) && !section.contains(BIOMES)) {
				section.store(BIOMES, containers.biomeContainerCodec(), blend(quarts, blended, chunkX, y, chunkZ));
			}
		}
	}

	private PalettedContainer<Holder<Biome>> blend(NoiseBiomeResolver quarts, BiomeManager blended, long chunkX, long sectionY, long chunkZ) {
		long quartX = QuartPos.fromSection(chunkX);
		long quartY = QuartPos.fromSection(sectionY);
		long quartZ = QuartPos.fromSection(chunkZ);
		Holder<Biome> first = quarts.getNoiseBiome(quartX, quartY, quartZ);
		PalettedContainer<Holder<Biome>> biomes = new PalettedContainer<>(first, containers.biomeStrategy());
		// PERF: a block's biome is one of those around it, so where all that can reach the cube are the same there is nothing to blend.
		boolean same = true;
		for (int i = 0; same && i < 6 * 6 * 6; i++) {
			same = first.equals(quarts.getNoiseBiome(quartX - 1 + i % 6, quartY - 1 + i / 6 % 6, quartZ - 1 + i / 36));
		}
		if (!same) {
			long minX = SectionPos.sectionToBlockCoord(chunkX);
			long minY = SectionPos.sectionToBlockCoord(sectionY);
			long minZ = SectionPos.sectionToBlockCoord(chunkZ);
			for (int y = 0; y < 16; y++) {
				for (int z = 0; z < 16; z++) {
					for (int x = 0; x < 16; x++) {
						biomes.set(x, y, z, blended.getBiome(minX + x, minY + y, minZ + z));
					}
				}
			}
		}
		return biomes;
	}
}
