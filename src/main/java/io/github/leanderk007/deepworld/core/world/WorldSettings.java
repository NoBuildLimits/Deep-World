/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.core.world;

import java.util.Map;

/**
 * A world's own settings, saved in its {@code deepworld.json} ({@link DeepWorldMarker}'s settings) and changed in the
 * game under Options, DeepWorld. A value left at its default is not saved; an entry that says nothing sensible reads
 * as the default, so that no edited file keeps a world from opening.
 *
 * <p>Loader-independent: no Minecraft classes. Immutable, any thread.
 *
 * @param verticalViewDistance       how many cubes up and down players see; 0: as far as across
 * @param voidDepth                  how many blocks below a dimension's floor the void begins to hurt; {@link #VOID_OFF}: never
 * @param verticalSimulationDistance how many cubes up and down of a player things run; 0: as far as across, the simulation distance
 * @param generationThreads          how many threads generate terrain; 0: as many as suit the processor
 */
public record WorldSettings(int verticalViewDistance, long voidDepth, int verticalSimulationDistance, int generationThreads) {

	/** The smallest and largest distance, vanilla's for its own. */
	public static final int MIN_DISTANCE = 2;
	public static final int MAX_DISTANCE = 32;
	/** Where vanilla's void begins to hurt: this many blocks below the world. */
	public static final long VANILLA_VOID_DEPTH = 64;
	/** The void hurts nowhere. */
	public static final long VOID_OFF = -1;
	/** The height of the key's range: the void is off anywhere beyond. */
	public static final long MAX_VOID_DEPTH = 1L << 37;
	/** More threads than any processor has cores for; {@link #threads} knows the real number. */
	public static final int MAX_THREADS = 1024;

	public static final WorldSettings DEFAULTS = new WorldSettings(0, VANILLA_VOID_DEPTH, 0, 0);

	private static final String VERTICAL_VIEW_DISTANCE = "verticalViewDistance";
	private static final String VOID_DEPTH = "voidDepth";
	private static final String VERTICAL_SIMULATION_DISTANCE = "verticalSimulationDistance";
	private static final String GENERATION_THREADS = "generationThreads";
	private static final String OFF = "off";

	public WorldSettings {
		if (!isDistance(verticalViewDistance) || !isDistance(verticalSimulationDistance) || voidDepth < VOID_OFF || voidDepth > MAX_VOID_DEPTH
				|| generationThreads < 0 || generationThreads > MAX_THREADS) {
			throw new IllegalArgumentException("not settings: " + verticalViewDistance + ", " + voidDepth + ", " + verticalSimulationDistance + ", "
					+ generationThreads);
		}
	}

	private static boolean isDistance(long distance) {
		return distance == 0 || distance >= MIN_DISTANCE && distance <= MAX_DISTANCE;
	}

	/** The settings nearest to these values, which may come from anywhere. */
	public static WorldSettings clamped(int verticalViewDistance, long voidDepth, int verticalSimulationDistance, int generationThreads) {
		return new WorldSettings(clampDistance(verticalViewDistance), Math.clamp(voidDepth, VOID_OFF, MAX_VOID_DEPTH),
				clampDistance(verticalSimulationDistance), Math.clamp(generationThreads, 0, MAX_THREADS));
	}

	private static int clampDistance(int distance) {
		return distance <= 0 ? 0 : Math.clamp(distance, MIN_DISTANCE, MAX_DISTANCE);
	}

	/** The settings among a marker's entries ({@link DeepWorldMarker#settings}). */
	public static WorldSettings of(Map<String, String> entries) {
		long view = number(entries.get(VERTICAL_VIEW_DISTANCE), 0);
		long simulation = number(entries.get(VERTICAL_SIMULATION_DISTANCE), 0);
		long threads = number(entries.get(GENERATION_THREADS), 0);
		String voidEntry = entries.get(VOID_DEPTH);
		long depth = OFF.equals(voidEntry) ? VOID_OFF : number(voidEntry, VANILLA_VOID_DEPTH);
		return new WorldSettings(isDistance(view) ? (int) view : 0, depth >= VOID_OFF && depth <= MAX_VOID_DEPTH ? depth : VANILLA_VOID_DEPTH,
				isDistance(simulation) ? (int) simulation : 0, threads >= 0 && threads <= MAX_THREADS ? (int) threads : 0);
	}

	private static long number(String entry, long otherwise) {
		try {
			return entry == null ? otherwise : Long.parseLong(entry.trim());
		} catch (NumberFormatException e) {
			return otherwise;
		}
	}

	/** {@code marker} with these settings, its other entries kept. */
	public DeepWorldMarker in(DeepWorldMarker marker) {
		DeepWorldMarker result = entry(marker, VERTICAL_VIEW_DISTANCE, verticalViewDistance, DEFAULTS.verticalViewDistance);
		result = voidDepth == VOID_OFF ? result.withSetting(VOID_DEPTH, OFF) : entry(result, VOID_DEPTH, voidDepth, DEFAULTS.voidDepth);
		result = entry(result, VERTICAL_SIMULATION_DISTANCE, verticalSimulationDistance, DEFAULTS.verticalSimulationDistance);
		return entry(result, GENERATION_THREADS, generationThreads, DEFAULTS.generationThreads);
	}

	private static DeepWorldMarker entry(DeepWorldMarker marker, String name, long value, long defaultValue) {
		return value == defaultValue ? marker.withoutSetting(name) : marker.withSetting(name, Long.toString(value));
	}

	/** How many cubes up and down a player sees whose view distance across is {@code viewDistance}. */
	public int verticalView(int viewDistance) {
		return verticalViewDistance == 0 ? viewDistance : verticalViewDistance;
	}

	/** How many cubes up and down of a player things run at the server's {@code simulationDistance}. */
	public int verticalSimulation(int simulationDistance) {
		return verticalSimulationDistance == 0 ? simulationDistance : verticalSimulationDistance;
	}

	/**
	 * How many cubes up and down of every player are loaded at the server's distances: what players see and what runs both
	 * have to be loaded. As across, a simulation distance beyond the view distance loads nothing more, unless the world
	 * sets the vertical one itself.
	 */
	public int verticalLoading(int viewDistance, int simulationDistance) {
		int simulated = verticalSimulationDistance == 0 ? Math.min(simulationDistance, viewDistance) : verticalSimulationDistance;
		return Math.max(verticalView(viewDistance), simulated);
	}

	/** How many threads generate terrain, where {@code automatic} suit a processor of {@code cores} cores. */
	public int threads(int automatic, int cores) {
		return generationThreads == 0 ? automatic : Math.clamp(generationThreads, 1, Math.max(1, cores));
	}

	/** The Y below which the void hurts in a dimension whose lowest generated block is at {@code floor}; {@link Long#MIN_VALUE}: nowhere. */
	public long voidBelow(long floor) {
		return voidDepth == VOID_OFF ? Long.MIN_VALUE : floor - voidDepth;
	}
}
