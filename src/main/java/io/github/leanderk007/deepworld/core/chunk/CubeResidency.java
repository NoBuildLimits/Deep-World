/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.core.chunk;

import io.github.leanderk007.deepworld.core.world.VerticalExtent;

import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Which 16×16×16 sections (cubes) a set of tickets keeps resident, as plain
 * arithmetic ("Everything in 16×16×16 sections", 8 December 2026): every cube
 * has its own level; no cube is special.
 *
 * <p>Levels work as vanilla's ticket levels do: a ticket has a level, lower is
 * stronger, and a cube's level from a ticket is the ticket's level plus the
 * cube's Chebyshev distance from it in three dimensions (vertical distance
 * counts like horizontal distance); a cube's level is the lowest any ticket
 * gives it. Every ticket has a Y. A ticket covers a box of cubes: one cube
 * ({@link Ticket#at}, {@link Ticket#player}) or an area ({@link Ticket#area},
 * {@code /forceload}: every cube that contains a position of the area). The
 * cubes inside the box have the ticket's level; distance counts from the box.
 *
 * <p>Distances are {@code long}s (the key's extent is 2^33 cubes tall) and
 * levels saturate at {@link #NO_LEVEL}. Plain Java, no Minecraft; stateless.
 */
public final class CubeResidency {

	/** The level of a cube no ticket reaches. */
	public static final int NO_LEVEL = Integer.MAX_VALUE;

	private CubeResidency() {
	}

	/** A cube's position in section coordinates (block coordinates divided by 16, rounded down). */
	public record Cube(long x, long y, long z) {

		/** The cube that contains block {@code blockX}/{@code blockY}/{@code blockZ}. */
		public static Cube containing(long blockX, long blockY, long blockZ) {
			return new Cube(blockX >> VerticalExtent.SECTION_SHIFT, blockY >> VerticalExtent.SECTION_SHIFT,
					blockZ >> VerticalExtent.SECTION_SHIFT);
		}
	}

	/**
	 * A ticket over the box of cubes {@code min} to {@code max} (inclusive,
	 * {@code min} not above {@code max} on any axis) with a level.
	 * {@code player} marks a player-equivalent ticket: a player, or a boss
	 * while a player is near it (decision 2 of 8 December 2026). The mark does
	 * not change levels; the ticket layer uses it where vanilla asks for players.
	 */
	public record Ticket(Cube min, Cube max, int level, boolean player) {

		public Ticket {
			Objects.requireNonNull(min, "min");
			Objects.requireNonNull(max, "max");
			if (min.x() > max.x() || min.y() > max.y() || min.z() > max.z()) {
				throw new IllegalArgumentException(min + " is not below " + max);
			}
		}

		/** A ticket at one cube: a portal, an ender pearl, a direct block request. */
		public static Ticket at(long x, long y, long z, int level) {
			Cube cube = new Cube(x, y, z);
			return new Ticket(cube, cube, level, false);
		}

		/** A player-equivalent ticket at one cube: a player, or a boss while a player is near it. */
		public static Ticket player(long x, long y, long z, int level) {
			Cube cube = new Cube(x, y, z);
			return new Ticket(cube, cube, level, true);
		}

		/**
		 * A ticket over every cube from {@code a} to {@code b}, corners in either
		 * order: {@code /forceload}'s area, given as the cubes that contain its
		 * two corner positions ({@link Cube#containing}).
		 */
		public static Ticket area(Cube a, Cube b, int level) {
			return new Ticket(
					new Cube(Math.min(a.x(), b.x()), Math.min(a.y(), b.y()), Math.min(a.z(), b.z())),
					new Cube(Math.max(a.x(), b.x()), Math.max(a.y(), b.y()), Math.max(a.z(), b.z())),
					level, false);
		}
	}

	private static int add(int level, long distance) {
		long sum = level + distance;
		return sum >= NO_LEVEL ? NO_LEVEL : (int) sum;
	}

	/** Distance along one axis from {@code value} to {@code min}..{@code max}: 0 inside. */
	private static long distance(long value, long min, long max) {
		if (value < min) {
			return min - value;
		}
		return value > max ? value - max : 0;
	}

	/** The level {@code ticket} gives {@code cube}: its level plus the cube's distance from the ticket's box. */
	public static int cubeLevel(Cube cube, Ticket ticket) {
		long distance = Math.max(distance(cube.y(), ticket.min().y(), ticket.max().y()),
				Math.max(distance(cube.x(), ticket.min().x(), ticket.max().x()),
						distance(cube.z(), ticket.min().z(), ticket.max().z())));
		return add(ticket.level(), distance);
	}

	/** The lowest level any of {@code tickets} gives {@code cube}. */
	public static int cubeLevel(Cube cube, Iterable<Ticket> tickets) {
		int best = NO_LEVEL;
		for (Ticket ticket : tickets) {
			best = Math.min(best, cubeLevel(cube, ticket));
		}
		return best;
	}

	/**
	 * Every cube inside {@code extent} whose level is at most {@code maxLevel}:
	 * for each ticket, the cubes within {@code maxLevel − level} of its box,
	 * clipped vertically to the extent. The work is the size of the result,
	 * never the height of the extent.
	 */
	public static Set<Cube> resident(VerticalExtent extent, Iterable<Ticket> tickets, int maxLevel) {
		Objects.requireNonNull(extent, "extent");
		Set<Cube> resident = new HashSet<>();
		for (Ticket ticket : tickets) {
			if (ticket.level() > maxLevel) {
				continue;
			}
			long radius = (long) maxLevel - ticket.level();
			long fromY = Math.max(extent.minSectionY(), ticket.min().y() - radius);
			long toY = Math.min(extent.maxSectionY(), ticket.max().y() + radius);
			for (long y = fromY; y <= toY; y++) {
				for (long x = ticket.min().x() - radius; x <= ticket.max().x() + radius; x++) {
					for (long z = ticket.min().z() - radius; z <= ticket.max().z() + radius; z++) {
						resident.add(new Cube(x, y, z));
					}
				}
			}
		}
		return resident;
	}
}
