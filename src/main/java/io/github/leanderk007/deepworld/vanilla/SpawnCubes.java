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

import java.util.ArrayList;
import java.util.List;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.gamerules.GameRules;

import io.github.leanderk007.deepworld.core.chunk.CubeResidency.Cube;
import io.github.leanderk007.deepworld.core.world.SpawnCap;
import io.github.leanderk007.deepworld.core.world.VerticalExtent;
import io.github.leanderk007.deepworld.vanilla.cube.CubeQueries;
import io.github.leanderk007.deepworld.vanilla.cube.CubeTickets;

/**
 * Natural spawning per cube, on the game's side (Goal 3, "Spawning"): which players count, where
 * their cubes are, and how many cubes lie within 8 of them. The arithmetic is {@link SpawnCap}'s.
 *
 * <p>The players are those vanilla's own counts use: for the cap, every player vanilla's chunk
 * counter tracks ({@code ChunkMap#skipPlayer}: a spectator only while spectators generate chunks);
 * for where attempts land, every player vanilla's spawn distance check accepts (no spectators).
 *
 * <p>Server thread only, like vanilla's spawning. Stateless.
 */
public final class SpawnCubes {

	private SpawnCubes() {
	}

	/** The extent of {@code level}'s cubes: its lowest to its highest section. */
	public static VerticalExtent extentOf(ServerLevel level) {
		return VerticalExtent.ofSections(level.getMinSectionY(), level.getMaxSectionY());
	}

	/** The cube holding block {@code pos}. */
	public static Cube cubeOf(BlockPos pos) {
		return new Cube(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4);
	}

	/** The cubes of the players the cap counts around. */
	public static List<Cube> countedPlayers(ServerLevel level) {
		boolean spectatorsCount = level.getGameRules().get(GameRules.SPECTATORS_GENERATE_CHUNKS);
		List<Cube> cubes = new ArrayList<>();
		for (ServerPlayer player : level.players()) {
			if (!player.isSpectator() || spectatorsCount) {
				cubes.add(cubeOf(player.blockPosition()));
			}
		}
		return cubes;
	}

	/** What the cap is computed from in place of vanilla's chunk count: the cubes within 8 of a counted player. */
	public static int cubesNearPlayers(ServerLevel level) {
		return Math.toIntExact(SpawnCap.cubesNearPlayers(extentOf(level), countedPlayers(level)));
	}

	/**
	 * Whether an attempt at {@code pos} may go ahead (everything-cubic step 24, Q7): its cube ticks with entities and lies
	 * within 8 of a player that spawning happens around. Outside the extent vanilla's levels decide the first part.
	 */
	public static boolean spawnsIn(ServerLevel level, BlockPos pos) {
		return CubeQueries.simulates(level, pos.getX(), pos.getY(), pos.getZ(), CubeTickets.ENTITY_TICKING)
				&& nearASpawningPlayer(level, pos);
	}

	/** Whether an attempt at {@code pos} lies in a cube within 8 of a player that spawning happens around. */
	public static boolean nearASpawningPlayer(ServerLevel level, BlockPos pos) {
		Cube cube = cubeOf(pos);
		for (ServerPlayer player : level.players()) {
			if (!player.isSpectator() && SpawnCap.near(cubeOf(player.blockPosition()), cube)) {
				return true;
			}
		}
		return false;
	}
}
