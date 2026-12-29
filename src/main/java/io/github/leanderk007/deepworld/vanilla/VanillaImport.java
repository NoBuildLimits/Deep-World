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

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import com.mojang.datafixers.DataFixer;
import com.mojang.serialization.Codec;

import org.jspecify.annotations.Nullable;

import net.minecraft.SharedConstants;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import net.minecraft.world.level.chunk.storage.SimpleRegionStorage;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.lighting.ChunkSkyLightSources;
import net.minecraft.world.level.storage.LevelStorageSource;

import io.github.leanderk007.deepworld.DeepWorld;
import io.github.leanderk007.deepworld.core.chunk.SurfaceTracker;
import io.github.leanderk007.deepworld.core.storage.DeepWorldStorage;
import io.github.leanderk007.deepworld.core.storage.StoredData;
import io.github.leanderk007.deepworld.core.storage.VanillaRegionReader;
import io.github.leanderk007.deepworld.core.world.VerticalExtent;

/**
 * The one-time conversion of a vanilla world into DeepWorld's storage (everything-cubic step 25, Q0): every
 * dimension's {@code region/}, {@code entities/} and {@code poi/} files are read, upgraded to the running game
 * by vanilla's own DataFixer (as vanilla does on every read) and written as cubes and 2D data, exactly as a
 * DeepWorld save writes them. The blocks, biomes, light, block entities, ticks, structure starts and references,
 * entities and points of interest are those of the vanilla files; each cube keeps its real Y (Q13: no height
 * limit comes back).
 *
 * <ul>
 *   <li>Only full chunks are converted, each with the job status {@code GENERATED} and a surface index built from
 *       its own blocks ({@link #withSurface}), so the generation jobs never touch them. Vanilla's chunks that never
 *       became full are left out: their X/Z is generated afresh, as vanilla would for that seed, and nothing is
 *       blended into the converted chunks.
 *   <li>The vanilla files are opened for reading only ({@link VanillaRegionReader}) and never written, moved or
 *       deleted; the player may delete them once the world has opened.
 *   <li>A chunk vanilla could not read either (a damaged slot, an unknown compression) is left out and counted, as
 *       vanilla would treat it as never generated. A chunk saved by a newer game fails the conversion.
 * </ul>
 *
 * <p>The marker ({@code WorldMarkerGate#beginImport}, {@code #finishImport}) is the caller's. Runs once on the
 * server thread before the levels are created ({@code MinecraftServerImportMixin}), with no level open, so no
 * storage of the world is open meanwhile; the DeepWorld storages it opens are closed (flushed) before it returns.
 * PERF: it reads and writes the whole world once.
 */
public final class VanillaImport {

	/** How many X/Zs may be on their way to the storage at once; each holds its tag in memory until it is encoded. */
	private static final int MAX_WRITES_ON_THEIR_WAY = 32;
	/** Vanilla's default data version of a point-of-interest chunk without one ({@code SectionStorage}). */
	private static final int POI_DEFAULT_DATA_VERSION = 1945;
	private static final String DATA_FIX_CONTEXT = "__context";
	private static final String HEIGHTMAPS = SerializableChunkData.HEIGHTMAPS_TAG;
	private static final String SECTIONS = SerializableChunkData.SECTIONS_TAG;
	private static final String BLOCK_STATES = "block_states";
	private static final String SECTION_Y = "Y";

	private VanillaImport() {
	}

	/** What a conversion of one kind of data of one dimension did. */
	record Counts(long converted, long notFull, long unreadable) {
	}

	/**
	 * Converts every dimension of the world ({@code access}'s folder) that the registry names.
	 *
	 * @throws IOException if a vanilla file cannot be read or the converted data cannot be stored; nothing is
	 *                     marked as converted then, and the next start converts again from the vanilla files
	 */
	public static void run(LevelStorageSource.LevelStorageAccess access, RegistryAccess registries, DataFixer fixer, long seed) throws IOException {
		long started = System.nanoTime();
		PalettedContainerFactory containers = PalettedContainerFactory.create(registries);
		Registry<LevelStem> stems = registries.lookupOrThrow(Registries.LEVEL_STEM);
		DeepWorld.LOGGER.info("Converting the vanilla world in '{}' into DeepWorld's storage; the vanilla files are only read",
				access.getLevelDirectory().path().getFileName());
		for (Map.Entry<ResourceKey<LevelStem>, LevelStem> stem : stems.entrySet()) {
			ResourceKey<Level> dimension = ResourceKey.create(Registries.DIMENSION, stem.getKey().identifier());
			Path dimensionRoot = access.getDimensionPath(dimension);
			CompoundTag context = ChunkMap.getChunkDataFixContextTag(dimension, stem.getValue().generator().getTypeNameForDataFixer());
			StoredUpgrade upgrade = StoredUpgrade.of(dimension, stem.getValue(), registries, containers, fixer, seed);
			Counts chunks = convert(dimensionRoot, "region", StoredData.CHUNKS, fixer, DataFixTypes.CHUNK, -1, context,
					(storage, x, z, tag) -> {
						// A full chunk of a game before 26.4 comes out of the DataFixer unfinished: its biomes are missing.
						upgrade.finishVanilla(tag, x, z);
						if (!ChunkTagSplitter.isFull(tag)) {
							return null;
						}
						// DeepWorld's read refuses a chunk tag of another X/Z (ChunkStorageBridge#decode).
						if (tag.getLongOr(SerializableChunkData.X_POS_TAG, Long.MIN_VALUE) != x
								|| tag.getLongOr(SerializableChunkData.Z_POS_TAG, Long.MIN_VALUE) != z) {
							throw new VanillaRegionReader.DamagedChunkException("chunk " + x + ", " + z + " holds the data of another chunk");
						}
						CompoundTag converted = withSurface(tag, containers);
						return ChunkStorageBridge.write(storage, x, z, () -> converted);
					});
			Counts entities = convert(dimensionRoot, "entities", StoredData.ENTITIES, fixer, DataFixTypes.ENTITY_CHUNK, -1, null,
					(storage, x, z, tag) -> CubeStorageBridge.write(storage, x, z, tag, CubeTagSplitter.ENTITY_CHUNKS));
			Counts poi = convert(dimensionRoot, "poi", StoredData.POI, fixer, DataFixTypes.POI_CHUNK, POI_DEFAULT_DATA_VERSION, null,
					(storage, x, z, tag) -> CubeStorageBridge.write(storage, x, z, tag, CubeTagSplitter.POI_CHUNKS));
			DeepWorld.LOGGER.info("Converted {}: {} chunks ({} never full, generated afresh; {} unreadable, as vanilla would read"
							+ " none of them), entities of {} chunks ({} unreadable), points of interest of {} chunks ({} unreadable)",
					dimension.identifier(), chunks.converted(), chunks.notFull(), chunks.unreadable(), entities.converted(),
					entities.unreadable(), poi.converted(), poi.unreadable());
		}
		DeepWorld.LOGGER.info("The vanilla world is converted ({} s). The vanilla files are no longer read; they may be deleted.",
				(System.nanoTime() - started) / 1_000_000_000L);
	}

	/** Stores one upgraded vanilla tag: the write's future, or {@code null} if the tag is not converted. */
	@FunctionalInterface
	private interface Writer {
		@Nullable CompletableFuture<Void> write(DeepWorldStorage storage, long chunkX, long chunkZ, CompoundTag tag) throws IOException;
	}

	/** Converts the region files in {@code dimensionRoot/folder} into a storage of kind {@code data}. Server thread. */
	private static Counts convert(Path dimensionRoot, String folder, StoredData data, DataFixer fixer, DataFixTypes type,
			int defaultDataVersion, @Nullable CompoundTag context, Writer writer) throws IOException {
		List<Path> files = regionFiles(dimensionRoot.resolve(folder));
		if (files.isEmpty()) {
			return new Counts(0, 0, 0);
		}
		long converted = 0;
		long notFull = 0;
		long unreadable = 0;
		AtomicReference<Throwable> failure = new AtomicReference<>();
		DeepWorldStorage storage = DimensionStorages.open(dimensionRoot, data);
		try {
			for (Path file : files) {
				try (VanillaRegionReader region = VanillaRegionReader.open(file)) {
					for (int slot = 0; slot < VanillaRegionReader.SLOTS; slot++) {
						if (!region.hasChunk(slot)) {
							continue;
						}
						CompletableFuture<Void> written;
						try {
							VanillaRegionReader.Payload payload = region.read(slot);
							long chunkX = payload.chunkX();
							long chunkZ = payload.chunkZ();
							CompoundTag tag = upgrade(decompress(payload), type, defaultDataVersion, context, fixer, data, chunkX, chunkZ);
							written = writer.write(storage, chunkX, chunkZ, tag);
						} catch (VanillaRegionReader.DamagedChunkException e) {
							DeepWorld.LOGGER.warn("Left out of the conversion of the {} of '{}': {}", data.label(), dimensionRoot, e.getMessage());
							unreadable++;
							continue;
						}
						if (written != null) {
							written.whenComplete((ok, error) -> {
								if (error != null) {
									failure.compareAndSet(null, error);
								}
							});
							converted++;
							storage.awaitWritesOnTheirWayBelow(MAX_WRITES_ON_THEIR_WAY);
						} else {
							notFull++;
						}
						if (failure.get() != null) {
							throw new IOException("Could not store the converted " + data.label() + " of '" + dimensionRoot + "'", failure.get());
						}
					}
				}
			}
		} finally {
			storage.close(); // waits for every write and flushes; throws if the flush fails
		}
		if (failure.get() != null || storage.failure() != null) {
			Throwable cause = failure.get() != null ? failure.get() : storage.failure();
			throw new IOException("Could not store the converted " + data.label() + " of '" + dimensionRoot + "'", cause);
		}
		return new Counts(converted, notFull, unreadable);
	}

	/** The vanilla region files ({@code r.<x>.<z>.mca}) in {@code folder}, sorted; none if there is no such folder. */
	static List<Path> regionFiles(Path folder) throws IOException {
		List<Path> files = new ArrayList<>();
		if (!Files.isDirectory(folder)) {
			return files;
		}
		try (DirectoryStream<Path> entries = Files.newDirectoryStream(folder)) {
			for (Path entry : entries) {
				if (Files.isRegularFile(entry) && VanillaRegionReader.regionOf(entry.getFileName().toString()).isPresent()) {
					files.add(entry);
				}
			}
		}
		files.sort(null);
		return files;
	}

	/** A stored stream to its tag, as vanilla's {@code RegionFile} reads it. */
	private static CompoundTag decompress(VanillaRegionReader.Payload payload) throws IOException {
		RegionFileVersion version = RegionFileVersion.fromId(payload.compression());
		String where = "chunk " + payload.chunkX() + ", " + payload.chunkZ();
		if (version == null || version == RegionFileVersion.VERSION_CUSTOM) {
			throw new VanillaRegionReader.DamagedChunkException(where + " has an unknown compression " + payload.compression());
		}
		try (DataInputStream in = new DataInputStream(version.wrap(new ByteArrayInputStream(payload.stream())))) {
			return NbtIo.read(in);
		} catch (IOException e) {
			throw new VanillaRegionReader.DamagedChunkException(where + " cannot be decompressed or read: " + e.getMessage());
		}
	}

	/**
	 * Brings a vanilla tag up to the running game's data version, as vanilla's {@code SimpleRegionStorage#upgradeChunkTag}
	 * does on reading it; a tag saved by a newer game fails.
	 */
	private static CompoundTag upgrade(CompoundTag tag, DataFixTypes type, int defaultDataVersion, @Nullable CompoundTag context,
			DataFixer fixer, StoredData data, long chunkX, long chunkZ) throws IOException {
		int current = SharedConstants.getCurrentVersion().dataVersion().version();
		int version = NbtUtils.getDataVersion(tag, defaultDataVersion);
		if (version > current) {
			throw new IOException("The " + data.label() + " of chunk " + chunkX + ", " + chunkZ + " were saved by a newer version of"
					+ " the game (data version " + version + ") than this one (" + current + "); the world is not converted");
		}
		if (version == current) {
			return tag;
		}
		SimpleRegionStorage.injectDatafixingContext(tag, context);
		CompoundTag upgraded = type.update(fixer, tag, version, current);
		upgraded.remove(DATA_FIX_CONTEXT);
		NbtUtils.addDataVersion(upgraded, current);
		return upgraded;
	}

	/**
	 * A full vanilla chunk tag as a DeepWorld save writes it (everything-cubic steps 15–16, Q4, Q5): each section with
	 * blocks gets its surface contributions, read from its blocks, and the chunk the X/Z's surface index built from them,
	 * for the heightmap kinds of a full chunk and the sky light sources' kinds, over the level's whole Y range. Vanilla's
	 * own heightmaps, which DeepWorld neither stores nor reads, are dropped. Everything else is left as it is.
	 */
	static CompoundTag withSurface(CompoundTag chunkTag, PalettedContainerFactory containers) throws IOException {
		Codec<PalettedContainer<BlockState>> blockStatesCodec = containers.blockStatesContainerCodec();
		Set<Heightmap.Types> types = ChunkStatus.FULL.heightmapsAfter();
		Set<String> kinds = new TreeSet<>();
		types.forEach(type -> kinds.add(type.getSerializationKey()));
		kinds.addAll(List.of(ChunkSkyLightSources.CLOSES_ABOVE, ChunkSkyLightSources.CLOSES_BELOW, ChunkSkyLightSources.LOWER_FACE));
		Map<Long, Map<String, SurfaceTracker.Contribution>> byCube = new TreeMap<>();
		ListTag sections = chunkTag.getListOrEmpty(SECTIONS);
		for (int i = 0; i < sections.size(); i++) {
			CompoundTag sectionTag = sections.getCompound(i).orElse(null);
			if (sectionTag == null || !(sectionTag.get(BLOCK_STATES) instanceof CompoundTag blockStatesTag)) {
				continue;
			}
			long y = sectionTag.getLongOr(SECTION_Y, 0L);
			PalettedContainer<BlockState> blocks = blockStatesCodec.parse(NbtOps.INSTANCE, blockStatesTag)
					.promotePartial(message -> DeepWorld.LOGGER.warn("Converting section {} of a vanilla chunk: {}", y, message))
					.getOrThrow(message -> new IOException("Cannot read the blocks of section " + y + " of a vanilla chunk: " + message));
			LevelChunkSection section = new LevelChunkSection(blocks, containers.createForBiomes());
			Map<String, SurfaceTracker.Contribution> contributions = new TreeMap<>();
			for (Heightmap.Types type : types) {
				contributions.put(type.getSerializationKey(), Heightmap.contribution(section, type));
			}
			contributions.putAll(ChunkSkyLightSources.contributions(section));
			kinds.addAll(contributions.keySet());
			byCube.put(y, contributions);
			byte[] stored = SurfaceTracker.encodeContributions(contributions);
			if (stored != null) {
				sectionTag.putByteArray(SerializableChunkData.SECTION_SURFACE_TAG, stored);
			}
		}
		chunkTag.remove(HEIGHTMAPS);
		chunkTag.putByteArray(SerializableChunkData.SURFACE_INDEX_TAG,
				SurfaceTracker.encodeIndex(SurfaceTracker.buildIndex(VerticalExtent.KEY, kinds, byCube)));
		return chunkTag;
	}
}
