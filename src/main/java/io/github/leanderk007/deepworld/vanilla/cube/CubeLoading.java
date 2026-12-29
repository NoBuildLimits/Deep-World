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

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.Codec;

import org.slf4j.Logger;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.ticks.SavedTick;

import io.github.leanderk007.deepworld.core.chunk.ChunkShape;
import io.github.leanderk007.deepworld.core.chunk.SectionColumn;
import io.github.leanderk007.deepworld.core.storage.DeepWorldStorage;
import io.github.leanderk007.deepworld.vanilla.ChunkTagSplitter;
import io.github.leanderk007.deepworld.vanilla.DeepWorldStorageOwner;
import io.github.leanderk007.deepworld.vanilla.StoredUpgrade;

/**
 * Every cube comes into memory and leaves it on its own, the band's as any other (Goal 3 step 8d,
 * "Cube states", "Unloaded cube", "Light"; everything-cubic step 11). The column ({@code LevelChunk})
 * is only the view of its cubes: vanilla's column level is the lowest level of its cubes (step 6), so
 * the view becomes full with the first loaded cube at its X/Z, and vanilla unloads it (Fabric's
 * {@code ServerChunkEvents} fire with both, Q9) only once no cube there belongs in memory. It still
 * keeps the view a little longer, while the column's level is 35–44: generation needs no neighbouring
 * column any more (jobs, step 13), but vanilla keeps a holder to level 44, where structure data is
 * prepared for a status asked for at those levels (a direct chunk request, {@code /locate}), and the
 * view of a column that was full stays in that holder. Since everything-cubic step 23 no cube of such a
 * view belongs in memory (every ticket that gives a cube a level holds a vanilla ticket on its column at
 * that level, so a column's level is never above its cubes'): its cubes only leave there, after their
 * save, and those a read brings in leave again. The view is found whatever its level
 * ({@link #columnView}), not only while it is full.
 *
 * <ul>
 *   <li>A cube is in memory while its loading level is {@link CubeTickets#RESIDENT} or lower: loaded,
 *       or one cube beyond, vanilla's margin in three dimensions.
 *   <li>Leaving: it is marked, its column is marked unsaved and put on vanilla's list of columns to
 *       save soon, and the save that stores it then takes it out of memory with its block entities,
 *       ticks and light ({@code LevelChunk#dropCubesMarkedForDrop}), as soon as nothing in that cube
 *       changed since, whatever the rest of the column does. It is stored-only afterwards, left as
 *       stored by later saves.
 *   <li>Coming back: it is read from storage (on the I/O thread) and put back on the server thread
 *       with its stored light (trusted, not propagated again), block entities and ticks; a direct
 *       block request does that at once ({@code ChunkAccess#loadCube}). Players who see the cube
 *       are sent it ({@link CubeSync#broadcastCube}).
 * </ul>
 *
 * <p>Server thread, except the storage read.
 */
public final class CubeLoading {

	private static final Logger LOGGER = LogUtils.getLogger();
	private static final Codec<List<SavedTick<Block>>> BLOCK_TICKS = SavedTick.codec(BuiltInRegistries.BLOCK.byNameCodec()).listOf();
	private static final Codec<List<SavedTick<Fluid>>> FLUID_TICKS = SavedTick.codec(BuiltInRegistries.FLUID.byNameCodec()).listOf();

	private final ServerLevel level;
	private final java.util.function.LongConsumer saveSoon;

	/**
	 * @param saveSoon puts a column ({@code ChunkPos} long) on vanilla's list of columns to save soon
	 *                 ({@code ChunkMap#chunksToEagerlySave}, at most every 10 s per column)
	 */
	public CubeLoading(ServerLevel level, java.util.function.LongConsumer saveSoon) {
		this.level = level;
		this.saveSoon = saveSoon;
	}

	/** The dimension. */
	public ServerLevel level() {
		return level;
	}

	/**
	 * A column became full ({@code LevelChunk#runPostLoad}): it can bring cubes in, and each of its cubes, stored or in
	 * memory, band or not, is matched to its level: those no ticket keeps leave after the next save, stored ones a ticket
	 * keeps are read.
	 */
	public void attach(LevelChunk chunk) {
		chunk.setCubeLoader(sectionY -> loadNow(chunk, sectionY));
		CubeTickets tickets = CubeQueries.tickets(level);
		if (tickets.extent() == null) {
			return;
		}
		ChunkShape<LevelChunkSection> shape = chunk.getShape();
		for (long sectionY : shape.presentIn(shape.extent().minSectionY(), shape.extent().maxSectionY())) {
			residencyChanged(chunk, sectionY, tickets.isCubeResident(SectionPos.asLong(chunk.getPos().x(), sectionY, chunk.getPos().z())));
		}
	}

	/** Cube {@code sectionPos} came into memory or left it ({@link CubeTickets#drainResidencyChanges}), band or not. */
	public void residencyChanged(long sectionPos, boolean resident) {
		LevelChunk chunk = columnView(level, SectionPos.x(sectionPos), SectionPos.z(sectionPos));
		if (chunk != null) {
			residencyChanged(chunk, SectionPos.y(sectionPos), resident);
		}
	}

	/**
	 * The view of the cubes at X/Z {@code (x, z)}: its column once it has been full, whatever its level now, until vanilla
	 * unloads it. {@code getChunkNow} finds it only while it is full (level 33 or below), but vanilla keeps it to level 44
	 * (see the class comment), and its cubes come and go there as anywhere. {@code null} if there is none, or the
	 * column has never been full (its cubes are matched to their levels when it becomes full, {@link #attach}). Server thread.
	 */
	public static LevelChunk columnView(ServerLevel level, long x, long z) {
		net.minecraft.server.level.ChunkHolder holder = level.getChunkSource().chunkMap.getUpdatingChunkIfPresent(ChunkPos.pack(x, z));
		// The FULL step's result stays when the column's level drops (only futures not yet done are cleared).
		return holder != null && holder.getChunkIfPresentUnchecked(net.minecraft.world.level.chunk.status.ChunkStatus.FULL) instanceof LevelChunk chunk
				? chunk
				: null;
	}

	private void residencyChanged(LevelChunk chunk, long sectionY, boolean resident) {
		ChunkShape<LevelChunkSection> shape = chunk.getShape();
		if (!shape.extent().containsSection(sectionY)) {
			return;
		}
		SectionColumn.State state = shape.state(sectionY);
		if (resident) {
			chunk.getCubesToDrop().remove(sectionY);
			if (state == SectionColumn.State.STORED) {
				loadLater(chunk, sectionY);
			}
		} else if (state == SectionColumn.State.LOADED && chunk.getCubesToDrop().add(sectionY)) {
			// A save of the column, not of its cubes: nothing in them changed (Step 1.3).
			chunk.markColumnUnsaved();
			saveSoon.accept(chunk.getPos().pack());
		}
	}

	/**
	 * Hands every cube that became loaded or entity ticking, or stopped, to the entity manager with its own visibility
	 * (Goal 3 step 8f): it loads, shows, ticks, stores and unloads the cube's entities by it (everything-cubic step 18).
	 * Server thread, from {@code DistanceManager#runAllUpdates}.
	 */
	public void refreshEntityVisibility(CubeTickets tickets) {
		CubeEntitySections entities = (CubeEntitySections) level;
		tickets.drainVisibilityChanges(cubeKey -> entities.deepworld$updateCubeEntities(cubeKey, CubeQueries.cubeEntityVisibility(tickets, cubeKey)));
	}

	private void loadLater(LevelChunk chunk, long sectionY) {
		read(chunk.getPos(), sectionY).whenCompleteAsync((payload, error) -> {
			if (error != null) {
				LOGGER.error("DeepWorld: could not read cube {} of chunk {}", sectionY, chunk.getPos(), error);
				return;
			}
			boolean current = columnView(level, chunk.getPos().x(), chunk.getPos().z()) == chunk;
			long sectionPos = SectionPos.asLong(chunk.getPos().x(), sectionY, chunk.getPos().z());
			if (current && chunk.getShape().state(sectionY) == SectionColumn.State.STORED && CubeQueries.tickets(level).isCubeResident(sectionPos)) {
				install(chunk, sectionY, payload.orElse(null));
			}
		}, level.getServer());
	}

	/** The cube loader of a server column: brings stored cube {@code sectionY} in now; {@code null} off the server thread. */
	private LevelChunkSection loadNow(LevelChunk chunk, long sectionY) {
		if (!level.getServer().isSameThread()) {
			return null;
		}
		try {
			LevelChunkSection cube = install(chunk, sectionY, read(chunk.getPos(), sectionY).join().orElse(null));
			CubeTickets tickets = CubeQueries.tickets(level);
			if (cube != null && tickets.extent() != null) {
				// Brought in for one read (a heightmap, a sky scan, /clone): it leaves again after the next save unless a ticket keeps it.
				residencyChanged(chunk, sectionY, tickets.isCubeResident(SectionPos.asLong(chunk.getPos().x(), sectionY, chunk.getPos().z())));
			}
			return cube;
		} catch (RuntimeException e) {
			LOGGER.error("DeepWorld: could not bring in cube {} of chunk {}", sectionY, chunk.getPos(), e);
			return null;
		}
	}

	/** The stored payload of cube {@code sectionY}, read on its own; empty if it has none. After any write of its X/Z on its way. */
	private CompletableFuture<Optional<byte[]>> read(ChunkPos pos, long sectionY) {
		DeepWorldStorage storage = ((DeepWorldStorageOwner) level.getChunkSource().chunkMap).deepworld$storage();
		return storage.readCube(pos.x(), sectionY, pos.z());
	}

	/**
	 * The light of stored cube {@code sectionY}, trusted, as the column read queues it (Q5): its layers, its status and,
	 * for a cube with blocks ({@code section}), the pins it ends: the light section under the cube was pinned while the cube
	 * was away (LevelChunk#dropCubesMarkedForDrop, Goal 4), and the cube's own if a column read left it in storage as the
	 * shade of what lies below it (everything-cubic step 16); the cube holds both again now. Light alone (no blocks) keeps
	 * the pins as they are, as an absent cube's light section does.
	 */
	private void installLight(LevelChunk chunk, long sectionY, CompoundTag sectionTag, LevelChunkSection section) {
		SectionPos sectionPos = SectionPos.of(chunk.getPos(), sectionY);
		DataLayer blockLight = sectionTag.getByteArray("BlockLight").map(DataLayer::new).orElse(null);
		DataLayer skyLight = sectionTag.getByteArray("SkyLight").map(DataLayer::new).orElse(null);
		boolean empty = section == null || section.hasOnlyAir();
		if (skyLight == null && !empty && level.dimensionType().hasSkyLight()) {
			// A cube with blocks other than air always has a sky light layer in the light engine, so it is saved without one only
			// when that layer is dark all through (SerializableChunkData#copyOf skips an empty layer, as vanilla does). Left out,
			// the light engine would make one up from the layers above it in memory, or fill it with 15 if there is none
			// (SkyLightSectionStorage#createDataLayer): sky light 15 inside solid blocks, trusted and never corrected. A cube of
			// air only is saved without one where it holds no layer (above the column's light data), and is left as it was.
			skyLight = new DataLayer();
		}
		LevelLightEngine light = level.getChunkSource().getLightEngine();
		// One light task per cube (everything-cubic step 16), then the check of its edges against its neighbours (Q15).
		if (light instanceof net.minecraft.server.level.ThreadedLevelLightEngine threaded) {
			threaded.initializeCube(sectionPos, blockLight, skyLight, empty, section != null);
			return;
		}
		if (blockLight != null) {
			light.queueSectionData(LightLayer.BLOCK, sectionPos, blockLight);
		}
		if (skyLight != null) {
			light.queueSectionData(LightLayer.SKY, sectionPos, skyLight);
		}
		light.updateSectionStatus(sectionPos, empty);
		if (section != null) {
			light.pinSection(LightLayer.SKY, SectionPos.of(chunk.getPos(), sectionY - 1), false);
			light.pinSection(LightLayer.SKY, sectionPos, false);
		}
	}

	/**
	 * Puts stored cube {@code sectionY} back from its payload: the section first, then its light, block
	 * entities and ticks. A payload without blocks makes the cube absent. Returns the section, or
	 * {@code null}.
	 */
	private LevelChunkSection install(LevelChunk chunk, long sectionY, byte[] payload) {
		if (payload == null) {
			LOGGER.error("DeepWorld: cube {} of chunk {} is marked stored but has no stored data; it stays as it is", sectionY, chunk.getPos());
			return null;
		}
		StoredUpgrade upgrade = StoredUpgrade.of(level);
		CompoundTag stored = ChunkTagSplitter.spliceCube(sectionY, payload);
		boolean older = upgrade.isOlder(stored);
		CompoundTag cube = upgrade.cube(stored, chunk.getPos().x(), chunk.getPos().z());
		CompoundTag sectionTag = cube.getListOrEmpty("sections").getCompound(0).orElse(null);
		if (sectionTag == null || !sectionTag.contains("block_states")) {
			chunk.getShape().remove(sectionY);
			// everything-cubic step 15: an absent cube contributes nothing to the surface index.
			Heightmap.putCubeContributions(chunk, sectionY, null);
			// everything-cubic step 16: light alone (a section of air a column read left in storage) is still light.
			if (sectionTag != null) {
				installLight(chunk, sectionY, sectionTag, null);
			}
			return null;
		}
		PalettedContainerFactory containers = level.palettedContainerFactory();
		LevelChunkSection section = new LevelChunkSection(
				containers.blockStatesContainerCodec().parse(NbtOps.INSTANCE, sectionTag.getCompoundOrEmpty("block_states")).getOrThrow(),
				sectionTag.getCompound("biomes").map(biomes -> containers.biomeContainerCodec().parse(NbtOps.INSTANCE, biomes).getOrThrow())
						.orElseGet(containers::createForBiomes));
		chunk.getShape().put(sectionY, section);
		// everything-cubic step 15 (Q4): the cube feeds the X/Z's surface index with its stored contributions; nothing changes
		// where the index already holds them. Contributions that cannot be read are read again from the cube's blocks.
		try {
			Heightmap.putStoredContributions(chunk, sectionY, sectionTag.getByteArray(SerializableChunkData.SECTION_SURFACE_TAG).orElse(null));
		} catch (java.io.IOException e) {
			LOGGER.warn("DeepWorld: the stored surface contributions of cube {} of chunk {} cannot be read ({}); reading its blocks",
					sectionY, chunk.getPos(), e.getMessage());
			Heightmap.putCubeContributions(chunk, sectionY, section);
		}

		installLight(chunk, sectionY, sectionTag, section);
		// everything-cubic step 18: the cube's points of interest are matched to its blocks, as vanilla does for every section
		// it reads (SerializableChunkData#read); the POI of this cube alone are read for it.
		level.getPoiManager().checkConsistencyWithBlocks(SectionPos.of(chunk.getPos(), sectionY), section);

		cube.getListOrEmpty("block_entities").compoundStream().forEach(tag -> {
			BlockPos pos = BlockEntity.getPosFromTag(chunk.getPos(), tag);
			BlockEntity blockEntity = BlockEntity.loadStatic(pos, chunk.getBlockState(pos), tag, level.registryAccess());
			if (blockEntity != null) {
				chunk.addAndRegisterBlockEntity(blockEntity);
			}
		});
		long gameTime = level.getGameTime();
		BLOCK_TICKS.parse(NbtOps.INSTANCE, cube.getListOrEmpty("block_ticks")).result()
				.ifPresent(ticks -> ticks.forEach(tick -> level.getBlockTicks().schedule(tick.unpack(gameTime, level.nextSubTickCount()))));
		FLUID_TICKS.parse(NbtOps.INSTANCE, cube.getListOrEmpty("fluid_ticks")).result()
				.ifPresent(ticks -> ticks.forEach(tick -> level.getFluidTicks().schedule(tick.unpack(gameTime, level.nextSubTickCount()))));
		if (older) {
			// Stored again in the running game's form, not upgraded at every load.
			chunk.markCubeUnsaved(sectionY);
		}
		// The players who see the cube get it (deepworld:cube, Step 1.6) once the light engine has taken its stored light.
		if (level.getChunkSource().getLightEngine() instanceof net.minecraft.server.level.ThreadedLevelLightEngine threaded) {
			threaded.waitForPendingTasks(chunk.getPos().x(), chunk.getPos().z()).thenRunAsync(() -> {
				if (level.getChunkSource().getChunkNow(chunk.getPos().x(), chunk.getPos().z()) == chunk && chunk.getLoadedCube(sectionY) == section) {
					CubeSync.broadcastCube(level, chunk, sectionY);
				}
			}, level.getServer());
		}
		return section;
	}
}
