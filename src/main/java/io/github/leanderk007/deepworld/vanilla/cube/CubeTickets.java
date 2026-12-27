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

import java.util.ArrayList;
import java.util.List;
import java.util.function.LongConsumer;

import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ChunkLevel;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.Ticket;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.TicketStorage;

import io.github.leanderk007.deepworld.core.world.ActiveSettings;
import io.github.leanderk007.deepworld.core.world.VerticalExtent;
import io.github.leanderk007.deepworld.core.world.WorldSettings;

/**
 * One dimension's tickets and the levels they give each cube ("Everything in 16×16×16 sections",
 * 8 December 2026; the rules are {@code core.chunk.CubeResidency}'s): every cube in the extent has its
 * own loading and simulation level; no cube is special.
 *
 * <p>Tickets with a Y are players, bosses, portals, ender pearls and forced cubes ({@code /forceload}). Each has vanilla's levels, at its cube
 * instead of its chunk: a player's loading level is that of vanilla's player loading tickets (entity
 * ticking within the view distance, loaded within the view distance + 2), its simulation level that
 * of vanilla's player simulation ticket; a boss's (the Ender Dragon, the Wither, the dragon fight's arena, while a player
 * sees the boss bar: everything-cubic step 22, decision 2) are a player's ({@link #addBoss}); a portal's and an ender pearl's are vanilla's tickets of
 * radius 3 and 2, and they expire after vanilla's timeouts unless placed again; a forced cube's is vanilla's forced ticket's
 * ({@link #FORCED}, everything-cubic step 21). Their levels spread in
 * three dimensions ({@link CubeLevels}).
 *
 * <p>The world's settings ({@link WorldSettings}) may give players other distances up and down than across. Their loading
 * tickets are then boxes of cubes instead of one ({@link #cover}); their simulation levels are always worked out from
 * where they are ({@link #playerSimulationLevel}), as each player may have a vertical distance of their own.
 *
 * <p>The spawn search's and a joining player's tickets (everything-cubic step 23, decision 3) are vanilla's column
 * tickets with the cubes they are for ({@link #addColumnTicketCube}): each such cube has the levels of its column's
 * tickets of that type for as long as the column has one, and they spread from there like any other ticket's.
 *
 * <p>Every other column ticket (a direct chunk request, a mod's ticket, {@code ServerLevel#setChunkForced}: Q14) reaches
 * no cube: it keeps the column, the view of its cubes, alive, and the blocks read or written through the view bring in
 * their cubes ({@code ChunkAccess#loadCube}), which leave again after the next save unless a ticket keeps them.
 *
 * <p>Vanilla's column levels are left to vanilla: they are never above the lowest level of the column's cubes, and
 * they only keep the column (the view of its cubes) alive.
 *
 * <p>Server thread only, as vanilla's {@code DistanceManager}.
 */
public final class CubeTickets {

	/** Vanilla's level of a loaded (full) chunk. */
	public static final int FULL = ChunkLevel.byStatus(FullChunkStatus.FULL);
	/** Vanilla's level of a block-ticking chunk. */
	public static final int BLOCK_TICKING = ChunkLevel.byStatus(FullChunkStatus.BLOCK_TICKING);
	/** Vanilla's level of an entity-ticking chunk. */
	public static final int ENTITY_TICKING = ChunkLevel.byStatus(FullChunkStatus.ENTITY_TICKING);
	/** Vanilla's portal ticket: radius 3 ({@code Entity#placePortalTicket}). */
	public static final int PORTAL_LEVEL = FULL - 3;
	/** Vanilla's ender pearl ticket: radius 2 ({@code ServerPlayer#placeEnderPearlTicket}). */
	public static final int ENDER_PEARL_LEVEL = FULL - 2;
	/** Vanilla's forced ticket ({@code TicketStorage#updateChunkForced}): a forced cube is loaded and simulated at this level. */
	public static final int FORCED = net.minecraft.server.level.ChunkMap.FORCED_TICKET_LEVEL;
	/**
	 * The highest loading level of a cube that is in memory: one above loaded, vanilla's margin in three
	 * dimensions (Goal 3, "Light": a cube whose blocks can change has its 26 neighbours in memory).
	 */
	public static final int RESIDENT = FULL + 1;
	/** The loading level of a cube no ticket reaches: not even in memory. */
	public static final int NO_LOADING = RESIDENT + 1;
	/** The simulation level of a cube no ticket reaches: not ticking (vanilla's simulation default). */
	public static final int NO_SIMULATION = FULL;

	private VerticalExtent extent;
	private int viewDistance;
	private int simulationDistance = 10;
	private WorldSettings settings = ActiveSettings.server();
	/** Ticks counted by {@link #tick}, for the portal and ender pearl timeouts. */
	private long ticks;

	/** Players per cube. */
	private final Long2IntOpenHashMap players = new Long2IntOpenHashMap();
	/** The cubes of the players' loading tickets ({@link #cover}): how many occupied cubes' tickets each is part of. */
	private final Long2IntOpenHashMap loadingSources = new Long2IntOpenHashMap();
	/** The vertical simulation distance at the players' cubes, the largest where several are in one ({@link #setVerticalSimulation}). */
	private Long2IntOpenHashMap verticalSimulation = new Long2IntOpenHashMap();
	/** Answers of {@link #playerSimulationLevel} since a player or a distance last changed. */
	private final Long2ByteOpenHashMap playerSimulation = new Long2ByteOpenHashMap();
	private static final int PLAYER_SIMULATION_KEPT = 1 << 16;
	/** Bosses per cube (everything-cubic step 22): player-equivalent tickets. */
	private final Long2IntOpenHashMap bosses = new Long2IntOpenHashMap();
	/** Boss tickets per column ({@code ChunkPos} long); each such column holds one vanilla DRAGON ticket at {@link #bossColumnLevel}. */
	private final Long2IntOpenHashMap bossColumns = new Long2IntOpenHashMap();
	/** The level of the DRAGON tickets the boss columns hold now. */
	private int bossColumnLevel = Integer.MAX_VALUE;
	/** The dimension's vanilla tickets, where the boss columns' DRAGON tickets go; {@code null} in tests that leave them out. */
	private TicketStorage ticketStorage;
	/** Portal and ender pearl tickets per cube: the tick count at which each expires. */
	private final Long2LongOpenHashMap portalsUntil = new Long2LongOpenHashMap();
	private final Long2LongOpenHashMap pearlsUntil = new Long2LongOpenHashMap();
	/** Forced cubes ({@code /forceload}, everything-cubic step 21), as {@code TicketStorage} tells of them. */
	private final LongOpenHashSet forced = new LongOpenHashSet();
	/** The cubes of column tickets ({@link #addColumnTicketCube}, everything-cubic step 23) per column ({@code ChunkPos} long). */
	private final Long2ObjectOpenHashMap<List<ColumnTicketCube>> columnTicketCubes = new Long2ObjectOpenHashMap<>();
	/** Cubes that became loaded or entity ticking, or stopped, since the last drain (entity visibility, step 8f; per cube, everything-cubic step 18). */
	private final LongOpenHashSet visibilityChanged = new LongOpenHashSet();
	/** Cubes in the extent whose residency changed since the last drain: whether each was resident before. */
	private final Long2BooleanOpenHashMap residentBefore = new Long2BooleanOpenHashMap();

	/**
	 * The loading levels are held one above vanilla's: at view distance 32 a player's own cube has level 31 − 32 = −1,
	 * which a tracker cannot hold, and flooring it at 0 lost the outer ring (vanilla's columns stay loaded out to 34
	 * there). Read back through {@link #loadingLevel}.
	 */
	private static final int LOADING_SHIFT = 1;

	private final CubeLevels loading = new CubeLevels(NO_LOADING + LOADING_SHIFT, this::loadingSource,
			(sectionPos, oldLevel, newLevel) -> loadingChanged(sectionPos, loadingLevel(oldLevel), loadingLevel(newLevel)));
	private final CubeLevels simulation = new CubeLevels(NO_SIMULATION, this::simulationSource, (sectionPos, oldLevel, newLevel) -> {
	});

	/** @param extent the extent of the dimension, or {@code null} until it is known ({@link #setShape}) */
	public CubeTickets(VerticalExtent extent) {
		this.extent = extent;
		this.playerSimulation.defaultReturnValue((byte) -1);
	}

	/** The extent of the dimension, or {@code null} while it is not known yet. */
	public VerticalExtent extent() {
		return extent;
	}

	/** Sets the extent, before the first ticket with a Y. */
	public void setShape(VerticalExtent extent) {
		if (!players.isEmpty() || !bosses.isEmpty() || !portalsUntil.isEmpty() || !pearlsUntil.isEmpty()) {
			throw new IllegalStateException("the extent is set before the first ticket");
		}
		this.extent = extent;
	}

	/**
	 * The cube a ticket at {@code sectionPos} counts at: its own, or, above or below the extent (a
	 * player over a real dimension's build limit), the extent's nearest cube, as vanilla's column
	 * ticket reaches the whole column from any height.
	 */
	private long inExtent(long sectionPos) {
		long y = SectionPos.y(sectionPos);
		if (extent == null || extent.containsSection(y)) {
			return sectionPos;
		}
		return SectionPos.asLong(SectionPos.x(sectionPos), extent.clampSection(y), SectionPos.z(sectionPos));
	}

	/** The cube a player in cube {@code sectionPos} counts at ({@link #addPlayer}). */
	public long cubeOf(long sectionPos) {
		return inExtent(sectionPos);
	}

	// ---- tickets ----

	/** A player is now in cube {@code sectionPos} (vanilla's {@code DistanceManager#addPlayer}). */
	public void addPlayer(long sectionPos) {
		long cube = inExtent(sectionPos);
		if (players.addTo(cube, 1) == 0) {
			cover(cube, 1);
			playerSimulation.clear();
		}
	}

	/** A player is no longer in cube {@code sectionPos} (vanilla's {@code DistanceManager#removePlayer}). */
	public void removePlayer(long sectionPos) {
		long cube = inExtent(sectionPos);
		if (players.addTo(cube, -1) <= 1) {
			players.remove(cube);
			cover(cube, -1);
			playerSimulation.clear();
		}
	}

	/** The server's view distance (vanilla's {@code DistanceManager#updatePlayerTickets}). */
	public void setViewDistance(int viewDistance) {
		if (viewDistance != this.viewDistance) {
			moveCover(() -> this.viewDistance = viewDistance);
			bosses.keySet().forEach(this::sourceChanged);
			bossColumnsChanged();
		}
	}

	/** The server's simulation distance (vanilla's {@code DistanceManager#updateSimulationDistance}). */
	public void setSimulationDistance(int simulationDistance) {
		if (simulationDistance != this.simulationDistance) {
			this.simulationDistance = simulationDistance;
			playerSimulation.clear();
			bosses.keySet().forEach(this::sourceChanged);
			bossColumnsChanged();
		}
	}

	/** The world's settings. */
	public void setSettings(WorldSettings settings) {
		if (!settings.equals(this.settings)) {
			moveCover(() -> this.settings = settings);
			playerSimulation.clear();
		}
	}

	/**
	 * How far up and down things run around each occupied cube ({@link WorldSettings#verticalSimulation} of the player
	 * there); around an occupied cube that is not listed, as far as across. Told every tick.
	 */
	public void setVerticalSimulation(Long2IntOpenHashMap distances) {
		if (!distances.equals(verticalSimulation)) {
			verticalSimulation = distances;
			playerSimulation.clear();
		}
	}

	/** The server's view distance, the greatest a player's is. */
	public int viewDistance() {
		return viewDistance;
	}

	/** Changes a distance that the players' loading tickets depend on. */
	private void moveCover(Runnable change) {
		players.keySet().forEach(cube -> cover(cube, -1));
		change.run();
		players.keySet().forEach(cube -> cover(cube, 1));
	}

	/**
	 * Adds ({@code change} 1) or takes away (−1) the loading ticket of the players in cube {@code centre}. A level spreads
	 * as far up and down as across, so a ticket that reaches farther one way than the other is a box of cubes, each with
	 * the level of the shorter distance: a stack as high as vertical exceeds horizontal, or a square as wide as horizontal
	 * exceeds vertical. Where the two are the same it is the cube alone. A box stays inside the extent and the key's range.
	 */
	private void cover(long centre, int change) {
		int vertical = settings.verticalLoading(viewDistance);
		int across = Math.max(0, viewDistance - vertical);
		int upAndDown = Math.max(0, vertical - viewDistance);
		long x = SectionPos.x(centre);
		long y = SectionPos.y(centre);
		long z = SectionPos.z(centre);
		for (long dy = -upAndDown; dy <= upAndDown; dy++) {
			if (dy != 0 && extent != null && !extent.containsSection(y + dy)) {
				continue;
			}
			for (long dx = -across; dx <= across; dx++) {
				for (long dz = -across; dz <= across; dz++) {
					long source = SectionPos.asLong(x + dx, y + dy, z + dz);
					if (SectionPos.x(source) != x + dx || SectionPos.z(source) != z + dz) {
						continue; // past the key's range
					}
					int before = loadingSources.addTo(source, change);
					if (before + change == 0) {
						loadingSources.remove(source);
					}
					if (before == 0 || before + change == 0) {
						loading.sourceChanged(source);
					}
				}
			}
		}
	}

	/** The dimension's vanilla tickets, where the columns of boss tickets get theirs ({@code DistanceManager}'s constructor). */
	public void setTicketStorage(TicketStorage ticketStorage) {
		this.ticketStorage = ticketStorage;
	}

	/**
	 * A boss is now in cube {@code sectionPos} while a player sees its boss bar (everything-cubic step 22, decision 2, Q10): a
	 * player-equivalent ticket, with a player's loading and simulation levels at its cube. Its column holds a vanilla DRAGON
	 * ticket meanwhile, which keeps the 2D views around it alive as a player's column tickets do.
	 */
	public void addBoss(long sectionPos) {
		long cube = inExtent(sectionPos);
		bosses.addTo(cube, 1);
		sourceChanged(cube);
		long column = ChunkPos.pack(SectionPos.x(cube), SectionPos.z(cube));
		if (bossColumns.addTo(column, 1) == 0 && ticketStorage != null) {
			ticketStorage.addTicket(column, new Ticket(TicketType.DRAGON, bossColumnLevel()));
		}
	}

	/** A boss is no longer in cube {@code sectionPos}, or no player sees its boss bar any more. */
	public void removeBoss(long sectionPos) {
		long cube = inExtent(sectionPos);
		if (bosses.addTo(cube, -1) <= 1) {
			bosses.remove(cube);
		}
		sourceChanged(cube);
		long column = ChunkPos.pack(SectionPos.x(cube), SectionPos.z(cube));
		if (bossColumns.addTo(column, -1) <= 1) {
			bossColumns.remove(column);
			if (ticketStorage != null) {
				ticketStorage.removeTicket(column, new Ticket(TicketType.DRAGON, bossColumnLevel));
			}
		}
	}

	/** A boss's loading level at its cube: a player's, floored at 0 as its column's ticket must be (no {@link #LOADING_SHIFT}). */
	private int bossLoadingLevel() {
		return Math.max(0, ENTITY_TICKING - viewDistance);
	}

	/**
	 * The level of the DRAGON ticket a boss column holds: the lower of a boss's loading and simulation levels, as one vanilla
	 * ticket both loads and simulates. Vanilla's column levels only keep the views alive; what loads and ticks is asked per cube.
	 */
	private int bossColumnLevel() {
		if (bossColumnLevel == Integer.MAX_VALUE) {
			bossColumnLevel = Math.min(bossLoadingLevel(), Math.max(0, ENTITY_TICKING - simulationDistance));
		}
		return bossColumnLevel;
	}

	/** The view or simulation distance changed: the boss columns' DRAGON tickets move to the new level. */
	private void bossColumnsChanged() {
		int old = bossColumnLevel;
		bossColumnLevel = Integer.MAX_VALUE;
		int level = bossColumnLevel();
		if (level == old || ticketStorage == null) {
			return;
		}
		bossColumns.keySet().forEach(column -> {
			ticketStorage.addTicket(column, new Ticket(TicketType.DRAGON, level));
			ticketStorage.removeTicket(column, new Ticket(TicketType.DRAGON, old));
		});
	}

	/** A portal ticket at {@code pos} (vanilla's {@code Entity#placePortalTicket}); placed again, its time starts over. */
	public void placePortalTicket(BlockPos pos) {
		long sectionPos = inExtent(SectionPos.asLong(pos));
		portalsUntil.put(sectionPos, ticks + TicketType.PORTAL.timeout());
		sourceChanged(sectionPos);
	}

	/** An ender pearl ticket at {@code pos} (vanilla's {@code ServerPlayer#placeEnderPearlTicket}). */
	public void placeEnderPearlTicket(BlockPos pos) {
		long sectionPos = inExtent(SectionPos.asLong(pos));
		pearlsUntil.put(sectionPos, ticks + TicketType.ENDER_PEARL.timeout());
		sourceChanged(sectionPos);
	}

	/** Cube {@code sectionPos} is now forced, or no longer ({@code TicketStorage#updateCubeForced}, everything-cubic step 21). */
	public void setForced(long sectionPos, boolean forced) {
		if (forced ? this.forced.add(sectionPos) : this.forced.remove(sectionPos)) {
			sourceChanged(sectionPos);
		}
	}

	/**
	 * Cube {@code sectionPos} takes the levels of its column's vanilla tickets of {@code type} for as long as the column has
	 * one (everything-cubic step 23, decision 3): the spawn search's cube at the generator's height and the one above, a
	 * joining player's cube. Called just before the column ticket is added (or added again); the cube keeps its levels
	 * until the last ticket of that type in its column goes ({@link #columnTicketsChanged}). A cube above or below the
	 * extent counts at the extent's nearest cube, as a player's does.
	 */
	public void addColumnTicketCube(TicketType type, long sectionPos) {
		long cube = inExtent(sectionPos);
		long column = ChunkPos.pack(SectionPos.x(cube), SectionPos.z(cube));
		List<ColumnTicketCube> cubes = columnTicketCubes.computeIfAbsent(column, ignored -> new ArrayList<>(2));
		for (ColumnTicketCube known : cubes) {
			if (known.type == type && known.sectionY == SectionPos.y(cube)) {
				return;
			}
		}
		ColumnTicketCube added = new ColumnTicketCube(type, SectionPos.y(cube));
		cubes.add(added);
		// The column may hold tickets of this type already (one added again only has its time reset, unheard).
		added.levelsFrom(ticketsOf(column));
		sourceChanged(cube);
	}

	/**
	 * Column {@code chunkPos}'s vanilla tickets changed (the ticket storage's listeners): the cubes asked for with its
	 * tickets ({@link #addColumnTicketCube}) take their new levels; those whose type has no ticket left there go.
	 */
	public void columnTicketsChanged(long chunkPos) {
		List<ColumnTicketCube> cubes = columnTicketCubes.get(chunkPos);
		if (cubes == null) {
			return;
		}
		List<Ticket> tickets = ticketsOf(chunkPos);
		long x = ChunkPos.getX(chunkPos);
		long z = ChunkPos.getZ(chunkPos);
		for (int i = cubes.size() - 1; i >= 0; i--) {
			ColumnTicketCube cube = cubes.get(i);
			boolean held = cube.levelsFrom(tickets);
			if (!held) {
				cubes.remove(i);
			}
			if (cube.changed || !held) {
				sourceChanged(SectionPos.asLong(x, cube.sectionY, z));
			}
		}
		if (cubes.isEmpty()) {
			columnTicketCubes.remove(chunkPos);
		}
	}

	private List<Ticket> ticketsOf(long chunkPos) {
		return ticketStorage == null ? List.of() : ticketStorage.getTickets(chunkPos);
	}

	/** A cube asked for with its column's vanilla tickets of one type, and the levels they give it now. */
	private static final class ColumnTicketCube {
		final TicketType type;
		final long sectionY;
		int loading = Integer.MAX_VALUE;
		int simulation = Integer.MAX_VALUE;
		/** Whether the last {@link #levelsFrom} changed a level. */
		boolean changed;

		ColumnTicketCube(TicketType type, long sectionY) {
			this.type = type;
			this.sectionY = sectionY;
		}

		/** Takes the levels of the tickets of its type among {@code tickets}; whether there is one. */
		boolean levelsFrom(List<Ticket> tickets) {
			int newLoading = Integer.MAX_VALUE;
			int newSimulation = Integer.MAX_VALUE;
			boolean held = false;
			for (Ticket ticket : tickets) {
				if (ticket.getType() == type) {
					held = true;
					if (type.doesLoad()) {
						newLoading = Math.min(newLoading, ticket.getTicketLevel());
					}
					if (type.doesSimulate()) {
						newSimulation = Math.min(newSimulation, ticket.getTicketLevel());
					}
				}
			}
			changed = newLoading != loading || newSimulation != simulation;
			loading = newLoading;
			simulation = newSimulation;
			return held;
		}
	}

	/** One tick: portal and ender pearl tickets whose time is up go, as vanilla's do. */
	public void tick() {
		ticks++;
		expire(portalsUntil);
		expire(pearlsUntil);
	}

	/** Whether these tickets keep the dimension active (vanilla's player simulation, portal and ender pearl tickets do). */
	public boolean keepsDimensionActive() {
		return !players.isEmpty() || !portalsUntil.isEmpty() || !pearlsUntil.isEmpty();
	}

	private void expire(Long2LongOpenHashMap until) {
		if (until.isEmpty()) {
			return;
		}
		LongArrayList expired = new LongArrayList();
		until.long2LongEntrySet().forEach(entry -> {
			if (entry.getLongValue() <= ticks) {
				expired.add(entry.getLongKey());
			}
		});
		for (int i = 0; i < expired.size(); i++) {
			until.remove(expired.getLong(i));
			sourceChanged(expired.getLong(i));
		}
	}

	private void sourceChanged(long sectionPos) {
		loading.sourceChanged(sectionPos);
		simulation.sourceChanged(sectionPos);
	}

	/** Held {@link #LOADING_SHIFT} above vanilla's level, so that view distance 32 keeps vanilla's reach. */
	private int loadingSource(long sectionPos) {
		int level = NO_LOADING;
		if (loadingSources.get(sectionPos) > 0) {
			level = ENTITY_TICKING - Math.min(viewDistance, settings.verticalLoading(viewDistance));
		}
		if (bosses.get(sectionPos) > 0) {
			level = Math.min(level, bossLoadingLevel());
		}
		level = Math.min(level, Math.min(ticketLevel(sectionPos), columnTicketLevel(sectionPos, false)));
		return Math.max(0, level + LOADING_SHIFT);
	}

	/** A loading level as held to vanilla's, never below 0 (vanilla has no lower level; every check is against 31 and above). */
	private static int loadingLevel(int held) {
		return Math.max(0, held - LOADING_SHIFT);
	}

	/** Every ticket's but the players' ({@link #playerSimulationLevel}). */
	private int simulationSource(long sectionPos) {
		int level = NO_SIMULATION;
		if (bosses.get(sectionPos) > 0) {
			level = Math.max(0, ENTITY_TICKING - simulationDistance);
		}
		return Math.min(level, Math.min(ticketLevel(sectionPos), columnTicketLevel(sectionPos, true)));
	}

	/** The level of the portal, ender pearl and forced tickets at cube {@code sectionPos}; all three load and simulate. */
	private int ticketLevel(long sectionPos) {
		int level = forced.contains(sectionPos) ? FORCED : Integer.MAX_VALUE;
		if (portalsUntil.containsKey(sectionPos)) {
			level = Math.min(level, PORTAL_LEVEL);
		}
		if (pearlsUntil.containsKey(sectionPos)) {
			level = Math.min(level, ENDER_PEARL_LEVEL);
		}
		return level;
	}

	/** The level cube {@code sectionPos} has from its column's tickets ({@link #addColumnTicketCube}), else {@link Integer#MAX_VALUE}. */
	private int columnTicketLevel(long sectionPos, boolean simulation) {
		if (columnTicketCubes.isEmpty()) {
			return Integer.MAX_VALUE;
		}
		List<ColumnTicketCube> cubes = columnTicketCubes.get(ChunkPos.pack(SectionPos.x(sectionPos), SectionPos.z(sectionPos)));
		int level = Integer.MAX_VALUE;
		if (cubes != null) {
			long y = SectionPos.y(sectionPos);
			for (ColumnTicketCube cube : cubes) {
				if (cube.sectionY == y) {
					level = Math.min(level, simulation ? cube.simulation : cube.loading);
				}
			}
		}
		return level;
	}

	private void loadingChanged(long sectionPos, int oldLevel, int newLevel) {
		// An entity section's visibility follows its cube's loading level (step 8f): tracked at FULL, ticking at ENTITY_TICKING.
		if ((oldLevel <= FULL) != (newLevel <= FULL) || (oldLevel <= ENTITY_TICKING) != (newLevel <= ENTITY_TICKING)) {
			visibilityChanged.add(sectionPos);
		}
		if ((oldLevel <= RESIDENT) != (newLevel <= RESIDENT) && extent != null && extent.containsSection(SectionPos.y(sectionPos))
				&& !residentBefore.containsKey(sectionPos)) {
			residentBefore.put(sectionPos, oldLevel <= RESIDENT);
		}
	}

	// ---- levels ----

	/** Brings every level up to date (vanilla runs its trackers' updates once per tick and on demand). */
	public void runAllUpdates() {
		loading.runAllUpdates();
		simulation.runAllUpdates();
	}

	/**
	 * Hands every cube in the extent that came into memory or left it since the last call to
	 * {@code consumer}, once, with whether it is in memory now ({@link #isCubeResident}); a cube that
	 * left and came back in between is not handed on.
	 */
	public void drainResidencyChanges(ResidencyConsumer consumer) {
		loading.runAllUpdates();
		if (residentBefore.isEmpty()) {
			return;
		}
		long[] cubes = residentBefore.keySet().toLongArray();
		boolean[] before = new boolean[cubes.length];
		for (int i = 0; i < cubes.length; i++) {
			before[i] = residentBefore.get(cubes[i]);
		}
		residentBefore.clear();
		for (int i = 0; i < cubes.length; i++) {
			boolean now = isCubeResident(cubes[i]);
			if (now != before[i]) {
				consumer.accept(cubes[i], now);
			}
		}
	}

	/** Hands every cube whose loading level became loaded or entity ticking, or stopped, to {@code consumer}, once (step 8f; everything-cubic step 18). */
	public void drainVisibilityChanges(LongConsumer consumer) {
		runAllUpdates();
		if (visibilityChanged.isEmpty()) {
			return;
		}
		long[] cubes = visibilityChanged.toLongArray();
		visibilityChanged.clear();
		for (long cube : cubes) {
			consumer.accept(cube);
		}
	}

	/** Takes a cube and whether it is in memory now. */
	@FunctionalInterface
	public interface ResidencyConsumer {
		void accept(long sectionPos, boolean resident);
	}

	/** Whether cube {@code sectionPos} belongs in memory (loading level {@link #RESIDENT} or below). */
	public boolean isCubeResident(long sectionPos) {
		return cubeLoadingLevel(sectionPos) <= RESIDENT;
	}

	/** Whether cube {@code sectionPos} is loaded by these tickets (within the view distance + 2 of a player). */
	public boolean isCubeLoaded(long sectionPos) {
		return cubeLoadingLevel(sectionPos) <= FULL;
	}

	/** The loading level these tickets give cube {@code sectionPos}; {@link #FULL} or below is loaded. */
	public int cubeLoadingLevel(long sectionPos) {
		loading.runAllUpdates();
		return loadingLevel(loading.level(sectionPos));
	}

	/** The simulation level these tickets give cube {@code sectionPos}. */
	public int cubeSimulationLevel(long sectionPos) {
		simulation.runAllUpdates();
		return Math.min(simulation.level(sectionPos), playerSimulationLevel(sectionPos));
	}

	/**
	 * The simulation level the players give cube {@code sectionPos}: entity ticking within the simulation distance of one
	 * across and within that player's own vertical distance up and down, one level more per cube beyond.
	 */
	private int playerSimulationLevel(long sectionPos) {
		if (players.isEmpty()) {
			return NO_SIMULATION;
		}
		int known = playerSimulation.get(sectionPos);
		if (known >= 0) {
			return known;
		}
		long x = SectionPos.x(sectionPos);
		long y = SectionPos.y(sectionPos);
		long z = SectionPos.z(sectionPos);
		int acrossLevel = Math.max(0, ENTITY_TICKING - simulationDistance);
		long level = NO_SIMULATION;
		for (LongIterator cubes = players.keySet().iterator(); cubes.hasNext(); ) {
			long cube = cubes.nextLong();
			int vertical = verticalSimulation.getOrDefault(cube, settings.verticalSimulation(simulationDistance));
			long across = acrossLevel + Math.max(Math.abs(SectionPos.x(cube) - x), Math.abs(SectionPos.z(cube) - z));
			long upAndDown = Math.max(0, ENTITY_TICKING - vertical) + Math.abs(SectionPos.y(cube) - y);
			level = Math.min(level, Math.max(across, upAndDown));
		}
		if (playerSimulation.size() >= PLAYER_SIMULATION_KEPT) {
			playerSimulation.clear();
		}
		playerSimulation.put(sectionPos, (byte) level);
		return (int) level;
	}

	/** Number of cubes these tickets reach for loading and, the players' apart, for simulation, for tests. */
	public int[] sizes() {
		return new int[] {loading.size(), simulation.size()};
	}
}
