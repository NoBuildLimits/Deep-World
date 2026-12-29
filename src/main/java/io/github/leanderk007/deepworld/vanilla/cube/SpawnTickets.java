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
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

/**
 * The cubes of the spawn search's and a joining player's tickets (everything-cubic step 23, decision 3). Vanilla's column
 * tickets stay as they are and keep the 2D views alive; the cubes they are for take their levels
 * ({@link CubeTickets#addColumnTicketCube}), so that only those cubes load, at whatever Y they are. Server thread.
 */
public final class SpawnTickets {

	private SpawnTickets() {
	}

	/**
	 * Before vanilla's SPAWN_SEARCH ticket for the candidate at X/Z {@code x}/{@code z} ({@code PlayerSpawnFinder}, which
	 * picks X/Z as vanilla does): the cube of the highest block the generator's height query gives there (its noise, no
	 * cube generated for it) and the cube above, where the spawn position lies. A cave world (a ceiling) asks the
	 * generator's spawn height instead, as vanilla's search does. The search then checks the real surface (the X/Z's
	 * surface index) and vanilla's rules; any other cube it reads is brought in for that read alone.
	 */
	public static void addSearchCubes(ServerLevel level, long x, long z) {
		ServerChunkCache chunks = level.getChunkSource();
		long topY = level.dimensionType().hasCeiling()
				? chunks.getGenerator().getSpawnHeight(level)
				: chunks.getGenerator().getFirstOccupiedHeight(x, z, Heightmap.Types.WORLD_SURFACE, level, chunks.randomState());
		long cubeX = SectionPos.blockToSectionCoord(x);
		long cubeY = SectionPos.blockToSectionCoord(topY);
		long cubeZ = SectionPos.blockToSectionCoord(z);
		CubeTickets tickets = CubeQueries.tickets(level);
		tickets.addColumnTicketCube(TicketType.SPAWN_SEARCH, SectionPos.asLong(cubeX, cubeY, cubeZ));
		tickets.addColumnTicketCube(TicketType.SPAWN_SEARCH, SectionPos.asLong(cubeX, cubeY + 1, cubeZ));
	}

	/**
	 * Before vanilla's PLAYER_SPAWN ticket ({@code PrepareSpawnTask}): the cube a joining player appears in, at any Y (a
	 * saved position far above or below vanilla's height included). Vanilla's radius of 3 spreads from that cube in three
	 * dimensions, as every cube ticket's level does.
	 */
	public static void addPlayerSpawnCube(ServerLevel level, Vec3 spawnPosition) {
		CubeQueries.tickets(level).addColumnTicketCube(TicketType.PLAYER_SPAWN, SectionPos.asLong(BlockPos.containing(spawnPosition)));
	}
}
