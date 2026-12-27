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

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.entity.Visibility;

import io.github.leanderk007.deepworld.core.world.VerticalExtent;

/**
 * Loaded-ness and ticking per cube for the game's queries (Goal 3, "Unloaded cube": loaded-ness
 * checks stop at the cube's edge). Each answers only what vanilla's column check leaves open: the
 * callers ask vanilla first and these narrow its answer down to the cube.
 *
 * <p>Every cube in the extent has its own levels (everything-cubic step 6): a position is loaded if its
 * cube is ({@link CubeTickets#cubeLoadingLevel}) and ticks if its cube does
 * ({@link CubeTickets#cubeSimulationLevel}). Vanilla's column levels are the lowest of the column's
 * cubes; outside the extent there is no cube, and vanilla's answer stands.
 *
 * <p>Server thread only; called from another thread, they leave vanilla's answer as it is.
 */
public final class CubeQueries {

	private CubeQueries() {
	}

	/** The dimension's tickets with a Y. */
	public static CubeTickets tickets(ServerLevel level) {
		return owner(level).deepworld$cubeTickets();
	}

	/** The dimension's cube loading (Goal 3 step 8d). */
	public static CubeLoading loading(ServerLevel level) {
		return owner(level).deepworld$cubeLoading();
	}

	private static CubeTicketsOwner owner(ServerLevel level) {
		return (CubeTicketsOwner) level.getChunkSource().chunkMap.getDistanceManager();
	}

	private static boolean applies(ServerLevel level) {
		return level.getServer().isSameThread() && tickets(level).extent() != null;
	}

	/**
	 * Whether the cube holding block {@code x}, {@code y}, {@code z} has a loading level of at most
	 * {@code maxLevel} ({@link CubeTickets#FULL}: loaded; {@link CubeTickets#ENTITY_TICKING}: what
	 * {@code /execute if loaded} asks for).
	 */
	public static boolean loaded(ServerLevel level, long x, long y, long z, int maxLevel) {
		if (!applies(level)) {
			return true;
		}
		long sectionX = SectionPos.blockToSectionCoord(x);
		long sectionY = SectionPos.blockToSectionCoord(y);
		long sectionZ = SectionPos.blockToSectionCoord(z);
		CubeTickets tickets = tickets(level);
		if (!tickets.extent().containsSection(sectionY)) {
			return true; // no cube there: vanilla's answer
		}
		return tickets.cubeLoadingLevel(SectionPos.asLong(sectionX, sectionY, sectionZ)) <= maxLevel;
	}

	/** Whether every cube of the box between the two corners (block coordinates, inclusive) is loaded. */
	public static boolean allLoaded(ServerLevel level, long x0, long y0, long z0, long x1, long y1, long z1) {
		if (!applies(level)) {
			return true;
		}
		VerticalExtent extent = VerticalExtent.ofSections(level.getMinSectionY(), level.getMaxSectionY());
		long fromY = extent.clampSection(SectionPos.blockToSectionCoord(Math.min(y0, y1)));
		long toY = extent.clampSection(SectionPos.blockToSectionCoord(Math.max(y0, y1)));
		for (long sectionX = SectionPos.blockToSectionCoord(Math.min(x0, x1)); sectionX <= SectionPos.blockToSectionCoord(Math.max(x0, x1)); sectionX++) {
			for (long sectionZ = SectionPos.blockToSectionCoord(Math.min(z0, z1)); sectionZ <= SectionPos.blockToSectionCoord(Math.max(z0, z1)); sectionZ++) {
				for (long sectionY = fromY; sectionY <= toY; sectionY++) {
					if (!loaded(level, sectionX << 4, sectionY << 4, sectionZ << 4, CubeTickets.FULL)) {
						return false;
					}
				}
			}
		}
		return true;
	}

	/**
	 * Whether block Y {@code y} lies in the extent: there the cube's own ticking levels apply (outside the
	 * extent there is no cube, and vanilla's answer stands).
	 */
	public static boolean hasCube(ServerLevel level, long y) {
		return applies(level) && tickets(level).extent().containsSection(SectionPos.blockToSectionCoord(y));
	}

	/**
	 * The visibility cube {@code cubeKey} has by its own loading level (Goal 3 step 8f; everything-cubic step 18): ticking
	 * at entity-ticking level, tracked where loaded, hidden otherwise, as vanilla's follows a column's full status. The
	 * entity manager takes the lower of this and the column's, and loads and stores the cube's entities by it. Whether a
	 * ticking entity moves is the entity gate's question, by the simulation level; every entity in the tick list still
	 * gets {@code checkDespawn}, as in vanilla.
	 */
	public static Visibility cubeEntityVisibility(CubeTickets tickets, long cubeKey) {
		int loading = tickets.cubeLoadingLevel(cubeKey);
		return loading <= CubeTickets.ENTITY_TICKING ? Visibility.TICKING : loading <= CubeTickets.FULL ? Visibility.TRACKED : Visibility.HIDDEN;
	}

	/**
	 * Whether the entities of the cube of block {@code x}, {@code y}, {@code z} are loaded (everything-cubic step 18): the
	 * cube's own, not its column's. Off the server thread, vanilla's answer ({@code columnLoaded}).
	 */
	public static boolean cubeEntitiesLoaded(ServerLevel level, long x, long y, long z, java.util.function.BooleanSupplier columnLoaded) {
		if (!applies(level)) {
			return columnLoaded.getAsBoolean();
		}
		long cubeKey = SectionPos.asLongIfKnown(SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(y), SectionPos.blockToSectionCoord(z));
		return cubeKey != -1L && ((CubeEntitySections) level).deepworld$areCubeEntitiesLoaded(cubeKey);
	}

	/**
	 * Whether a scheduled tick at {@code pos} runs now (Goal 3 step 8e): if its cube is block ticking;
	 * outside the extent, as vanilla.
	 */
	public static boolean blockTicks(ServerLevel level, BlockPos pos) {
		if (!applies(level)) {
			return true;
		}
		CubeTickets tickets = tickets(level);
		long sectionY = SectionPos.blockToSectionCoord(pos.getY());
		if (!tickets.extent().containsSection(sectionY)) {
			return true;
		}
		return tickets.cubeSimulationLevel(SectionPos.asLong(pos)) <= CubeTickets.BLOCK_TICKING;
	}

	/**
	 * Whether the scheduled ticks of cube {@code cubeKey} ({@code SectionPos#asLong}) run (Step 1.4): the cube has its
	 * entities (everything-cubic step 18) and block-ticks ({@link #blockTicks}); vanilla's answer {@code columnTicks} where cubes do not
	 * apply.
	 */
	public static boolean cubeTicks(ServerLevel level, long cubeKey, boolean columnTicks) {
		if (!applies(level)) {
			return columnTicks;
		}
		long x = SectionPos.x(cubeKey);
		long z = SectionPos.z(cubeKey);
		BlockPos corner = new BlockPos(SectionPos.sectionToBlockCoord(x), SectionPos.sectionToBlockCoord(SectionPos.y(cubeKey)), SectionPos.sectionToBlockCoord(z));
		// everything-cubic step 18: the cube's entities, not its column's.
		return ((CubeEntitySections) level).deepworld$areCubeEntitiesLoaded(cubeKey) && blockTicks(level, corner);
	}

	/**
	 * Whether cube {@code cubeKey} ({@code SectionPos#asLong}) gets random ticks (everything-cubic step 17): if it is
	 * entity ticking by its own level, as vanilla's {@code ServerLevel#tickChunk} gives each section of an entity-ticking
	 * column; outside the extent, as vanilla.
	 */
	public static boolean randomTicks(ServerLevel level, long cubeKey) {
		if (!applies(level)) {
			return true;
		}
		CubeTickets tickets = tickets(level);
		if (!tickets.extent().containsSection(SectionPos.y(cubeKey))) {
			return true;
		}
		return tickets.cubeSimulationLevel(cubeKey) <= CubeTickets.ENTITY_TICKING;
	}

	/**
	 * Whether the cube holding block {@code x}, {@code y}, {@code z} has a simulation level of at most
	 * {@code maxLevel} ({@link CubeTickets#BLOCK_TICKING}, {@link CubeTickets#ENTITY_TICKING}); outside
	 * the extent always (vanilla's levels decide there).
	 */
	public static boolean simulates(ServerLevel level, long x, long y, long z, int maxLevel) {
		if (!hasCube(level, y)) {
			return true;
		}
		long sectionPos = SectionPos.asLong(SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(y), SectionPos.blockToSectionCoord(z));
		return tickets(level).cubeSimulationLevel(sectionPos) <= maxLevel;
	}
}
