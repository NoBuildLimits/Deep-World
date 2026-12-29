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

import io.github.leanderk007.deepworld.core.storage.ColumnDataCodec;
import io.github.leanderk007.deepworld.core.storage.ColumnKey;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;

/**
 * The rules for generation jobs (everything-cubic Q1): vanilla's pipeline runs
 * as a temporary job over the generated range of one X/Z, its output is split
 * into 16×16×16 sections at once, and the job is never stored, ticketed or
 * kept resident. Cubes outside the generated range are born empty, without a job.
 *
 * <p><b>What a job for target X/Z C does.</b> It runs vanilla's statuses
 * ({@link Stage}) in order. Each stage runs over the square of X/Z within
 * {@link Stage#radius()} of C, the radius vanilla's {@code ChunkPyramid}
 * requirements add up to: structure starts within 11, references and noise
 * biomes within 3, block biomes and terrain (noise, surface, carvers) within 2,
 * features within 1, light within 1, spawning at C. Features run in {@link #featureOrder()}, one
 * after the other, each writing into its own 3×3. Then C's blocks are final
 * (vanilla: a chunk is full only when its whole 3×3 has run features), and
 * the job installs C's cubes; everything else the job built is thrown away.
 *
 * <p><b>Neighbour needs are jobs, not tickets.</b> Blocks, biomes and light of
 * neighbours live only in the job's own temporary proto data. Structure starts
 * and references are 2D data: a job reads them from the 2D store where the
 * X/Z's {@link Status} says they are stored, and otherwise computes and stores
 * them first ({@link #structureWork}). Nothing here needs a 2D view or a
 * ticket at any neighbour, so a 2D view can go as soon as its last resident
 * cube leaves.
 *
 * <p><b>Identical worlds for the same seed.</b> A job never reads a cube of the
 * running world, resident or stored: an out-of-memory neighbour is never read as
 * air, and a player's change to a neighbour never leaks into new terrain. It reads
 * only the seed, the stored structure starts and references, and its own proto
 * data. So a target's cubes depend on the seed and the target alone, not on the
 * order X/Z are generated in. Up to {@link Stage#TERRAIN} an X/Z's proto data is
 * such a pure function and may be shared between jobs (as copies); from
 * {@link Stage#FEATURES} on it belongs to one job. The cost is that every job
 * runs features nine times (once per X/Z of the target's 3×3) where vanilla runs
 * them once per X/Z (PERF). Where neighbouring features overlap, vanilla's result
 * depends on its generation order and DeepWorld's on {@link #featureOrder()}.
 *
 * <p><b>Installing.</b> The job's output for a cube is installed only if no
 * generated cube exists there yet ({@link #installs}), so a repeated or
 * repaired job never overwrites a cube. Every cube of the generated range is
 * installed, empty ones included and each marked generated, before the X/Z's
 * status becomes {@link Status#GENERATED}; a crash in between just reruns the job.
 *
 * <p>Plain Java, no Minecraft. Everything is stateless and thread-safe except
 * {@link JobTable}, which is thread-safe by itself.
 */
public final class GenerationJobs {

	/**
	 * How far carvers reach: vanilla carves an X/Z with the carvers of every
	 * X/Z within 8, read from their biomes ({@code NoiseBasedChunkGenerator#generateCarvers}).
	 * They need nothing of those X/Z but a proto at {@link Stage#STRUCTURE_STARTS},
	 * which {@link Stage#TERRAIN}'s structure reach already covers.
	 */
	public static final int CARVER_REACH = 8;

	private GenerationJobs() {
	}

	/**
	 * The job status byte of an X/Z in the 2D store ({@link ColumnDataCodec}).
	 * What it records is only what outlives a job: the X/Z's own structure
	 * starts, its references, and whether its cubes were installed. Each value
	 * includes the ones below it; a status only ever rises ({@link #advance}).
	 * SAVE: storage format 7.
	 */
	public enum Status {
		/** No job has run here: no 2D data of generation. */
		NONE(ColumnDataCodec.NO_JOB),
		/** The X/Z's structure starts are stored. */
		STRUCTURE_STARTS(1),
		/** Its structure references are stored too (from the starts within 8). */
		STRUCTURE_REFERENCES(2),
		/** A job for this X/Z finished: every cube of its generated range was installed, marked generated. */
		GENERATED(3);

		private final int code;

		Status(int code) {
			this.code = code;
		}

		/** The byte stored for this status. */
		public int code() {
			return code;
		}

		/**
		 * The status stored as {@code code}.
		 *
		 * @throws IllegalArgumentException for a byte no status uses (damaged or newer data)
		 */
		public static Status ofCode(int code) {
			for (Status status : values()) {
				if (status.code == code) {
					return status;
				}
			}
			throw new IllegalArgumentException("unknown generation job status " + code);
		}

		/** True if this status includes {@code other}. */
		public boolean reached(Status other) {
			return compareTo(other) >= 0;
		}

		/** The status after {@code done} was reached: the higher of the two. */
		public Status advance(Status done) {
			return reached(done) ? this : done;
		}
	}

	/**
	 * Vanilla's generation statuses as stages of a job, in order. The
	 * requirements mirror vanilla's {@code ChunkPyramid.GENERATION_PYRAMID} in 26.4:
	 * a stage runs at an X/Z only after the stage before it ran there, and
	 * after each required stage ran at every X/Z within the given distance.
	 */
	public enum Stage {
		STRUCTURE_STARTS(Status.STRUCTURE_STARTS),
		STRUCTURE_REFERENCES(Status.STRUCTURE_REFERENCES),
		/** One biome per 4×4×4 blocks. */
		NOISE_BIOMES(null),
		/** Every block's biome, blended from the noise biomes around it. */
		BIOMES(null),
		TERRAIN(null),
		FEATURES(null),
		INITIALIZE_LIGHT(null),
		LIGHT(null),
		SPAWN(null),
		FULL(null);

		private final Status stored;
		private int radius;

		Stage(Status stored) {
			this.stored = stored;
		}

		/**
		 * The status the 2D store keeps once this stage ran at an X/Z, or
		 * {@code null} if the stage's result lives only in a job.
		 */
		public Status stored() {
			return stored;
		}

		/** How far from the target X/Z (square distance, in X/Z) a job needs this stage. */
		public int radius() {
			return radius;
		}

		static {
			Map<Stage, Map<Stage, Integer>> requires = new EnumMap<>(Stage.class);
			requires.put(STRUCTURE_REFERENCES, Map.of(STRUCTURE_STARTS, 8));
			requires.put(NOISE_BIOMES, Map.of(STRUCTURE_STARTS, 8));
			requires.put(BIOMES, Map.of(NOISE_BIOMES, 1));
			requires.put(TERRAIN, Map.of(STRUCTURE_STARTS, 8));
			requires.put(FEATURES, Map.of(STRUCTURE_STARTS, 8, TERRAIN, 1));
			requires.put(LIGHT, Map.of(INITIALIZE_LIGHT, 1));
			requires.put(SPAWN, Map.of(FEATURES, 1));
			Stage[] stages = values();
			// Requirements only point to earlier stages, so walking back from FULL
			// sees every stage that needs this one before this one.
			for (int i = stages.length - 1; i >= 0; i--) {
				Stage stage = stages[i];
				int radius = i == stages.length - 1 ? 0 : stages[i + 1].radius;
				for (Map.Entry<Stage, Map<Stage, Integer>> entry : requires.entrySet()) {
					Integer distance = entry.getValue().get(stage);
					if (distance != null) {
						radius = Math.max(radius, entry.getKey().radius + distance);
					}
				}
				stage.radius = radius;
			}
		}
	}

	/** Where a cube comes from when the game asks for it. */
	public enum Origin {
		/** Read it back from storage. */
		LOAD,
		/** Start or join the job of its X/Z, which installs it. */
		JOB,
		/** It is born empty, marked generated, without a job. */
		BORN_EMPTY
	}

	/**
	 * Where the cube at section Y {@code cubeY} comes from. A stored cube
	 * marked generated is always read back, inside the generated range or not,
	 * whatever its X/Z's status says. Any other cube is the job's inside the
	 * generated range (a stored cube not marked generated holds nothing yet; a
	 * missing cube of an X/Z already {@link Status#GENERATED} is repaired) and
	 * born empty outside it.
	 *
	 * @param generatedRange  the sections vanilla generates in this dimension
	 * @param stored          whether the cube's slot exists in storage
	 * @param storedGenerated whether the stored cube is marked generated; ignored if not stored
	 */
	public static Origin originOf(long cubeY, VerticalExtent generatedRange, boolean stored, boolean storedGenerated) {
		if (stored && storedGenerated) {
			return Origin.LOAD;
		}
		return generatedRange.containsSection(cubeY) ? Origin.JOB : Origin.BORN_EMPTY;
	}

	/**
	 * Whether a finished job installs its output for the cube at section Y
	 * {@code cubeY}: only inside the generated range, and only where no
	 * generated cube exists yet, resident or stored.
	 */
	public static boolean installs(long cubeY, VerticalExtent generatedRange, boolean generatedCubeExists) {
		return generatedRange.containsSection(cubeY) && !generatedCubeExists;
	}

	/** An offset from the target X/Z, in X/Z. */
	public record Offset(int dx, int dz) {
	}

	private static final List<Offset> FEATURE_ORDER = List.copyOf(offsets(Stage.FEATURES.radius()));

	/**
	 * The order a job runs features in over the target's 3×3: rows of
	 * increasing Z, each from low to high X. Fixed, so a job's result does not
	 * depend on which neighbours were generated before.
	 */
	public static List<Offset> featureOrder() {
		return FEATURE_ORDER;
	}

	private static List<Offset> offsets(int radius) {
		List<Offset> offsets = new ArrayList<>((2 * radius + 1) * (2 * radius + 1));
		for (int dz = -radius; dz <= radius; dz++) {
			for (int dx = -radius; dx <= radius; dx++) {
				offsets.add(new Offset(dx, dz));
			}
		}
		return offsets;
	}

	/**
	 * True if the job of {@code target} stays inside the key: every X/Z within
	 * {@link Stage#STRUCTURE_STARTS}' radius is addressable. Vanilla's own
	 * margin ({@code ChunkPyramid.MAX_CHUNK_COORDINATE_VALUE}) is wider, so the
	 * game never starts a job that does not fit.
	 */
	public static boolean fits(ColumnKey target) {
		long reach = Stage.STRUCTURE_STARTS.radius();
		return target.cx() - reach >= ColumnKey.MIN_COORDINATE && target.cx() + reach <= ColumnKey.MAX_COORDINATE
				&& target.cz() - reach >= ColumnKey.MIN_COORDINATE && target.cz() + reach <= ColumnKey.MAX_COORDINATE;
	}

	/**
	 * The X/Z where the job of {@code target} runs {@code stage}, in the same
	 * order as {@link #featureOrder()} (rows of increasing Z, low to high X).
	 *
	 * @throws IllegalArgumentException if the job does not {@link #fits fit} in the key
	 */
	public static List<ColumnKey> area(ColumnKey target, Stage stage) {
		requireFits(target);
		List<Offset> offsets = offsets(stage.radius());
		List<ColumnKey> area = new ArrayList<>(offsets.size());
		for (Offset offset : offsets) {
			area.add(new ColumnKey(target.cx() + offset.dx(), target.cz() + offset.dz()));
		}
		return area;
	}

	/**
	 * The 2D work the jobs of {@code targets} need before they can start, for
	 * one of the two stored stages: every X/Z within the stage's radius of a
	 * target whose status has not reached the stage, each once, in the order
	 * first met. These are the neighbour jobs: each computes and stores an
	 * X/Z's structure starts (or, after all starts within 8 are stored, its
	 * references) and raises its status. Do all {@link Stage#STRUCTURE_STARTS}
	 * work before any {@link Stage#STRUCTURE_REFERENCES} work.
	 *
	 * @param statusOf the job status of an X/Z, as the 2D store has it
	 * @throws IllegalArgumentException if {@code stage} is not stored, or a job does not fit in the key
	 */
	public static Set<ColumnKey> structureWork(Collection<ColumnKey> targets, Stage stage, Function<ColumnKey, Status> statusOf) {
		Status needed = stage.stored();
		if (needed == null) {
			throw new IllegalArgumentException(stage + " is not stored; it runs inside the job");
		}
		Set<ColumnKey> seen = new LinkedHashSet<>();
		Set<ColumnKey> work = new LinkedHashSet<>();
		for (ColumnKey target : targets) {
			for (ColumnKey key : area(target, stage)) {
				if (seen.add(key) && !statusOf.apply(key).reached(needed)) {
					work.add(key);
				}
			}
		}
		return work;
	}

	/**
	 * The 2D data of an X/Z once structure work stored its structure data {@code structures} (opaque here) at
	 * {@code status}: its starts ({@link Status#STRUCTURE_STARTS}), or its starts and references
	 * ({@link Status#STRUCTURE_REFERENCES}). {@code null} if the stored status has already reached {@code status}:
	 * a status only rises and what it records never changes, so a late or repeated piece of work writes nothing. The
	 * surface index stored is kept.
	 *
	 * @param stored the X/Z's stored 2D data ({@link ColumnDataCodec}), or {@code null} if it has none
	 * @throws IOException              if the stored 2D data cannot be read
	 * @throws IllegalArgumentException if {@code status} is not one that structure work stores
	 */
	public static byte[] withStructures(byte[] stored, Status status, byte[] structures) throws IOException {
		if (status != Status.STRUCTURE_STARTS && status != Status.STRUCTURE_REFERENCES) {
			throw new IllegalArgumentException(status + " is not stored by structure work");
		}
		Objects.requireNonNull(structures, "structures");
		ColumnDataCodec.ColumnData before = stored == null ? null : ColumnDataCodec.decode(stored);
		if (before != null && Status.ofCode(before.jobStatus()).reached(status)) {
			return null;
		}
		return ColumnDataCodec.encode(new ColumnDataCodec.ColumnData(status.code(), before == null ? null : before.surfaceIndex(), structures));
	}

	private static void requireFits(ColumnKey target) {
		if (!fits(target)) {
			throw new IllegalArgumentException("the generation job of " + target + " reaches outside the key");
		}
	}

	/**
	 * The jobs running right now, at most one per X/Z: a request for an X/Z
	 * whose job is running joins it instead of starting another. Use one table
	 * per kind of job (target jobs, structure work).
	 *
	 * <p>Thread-safe: called from the server thread and from generation
	 * workers off the main thread.
	 *
	 * @param <H> the handle of a running job, such as its future
	 */
	public static final class JobTable<H> {

		private final ConcurrentHashMap<ColumnKey, H> running = new ConcurrentHashMap<>();

		/**
		 * The running job of {@code key}, or a new one from {@code start} if
		 * none runs; {@link Admission#started()} says which. {@code start} runs
		 * at most once, under the table's lock for that X/Z: it should only make
		 * the handle, and the caller starts the work after this returns.
		 */
		public Admission<H> startOrJoin(ColumnKey key, Supplier<H> start) {
			Objects.requireNonNull(start, "start");
			boolean[] started = {false};
			H handle = running.computeIfAbsent(key, k -> {
				started[0] = true;
				return Objects.requireNonNull(start.get(), "job handle");
			});
			return new Admission<>(handle, started[0]);
		}

		/**
		 * Ends the job {@code handle} of {@code key}; false if it is not the
		 * running one (already ended, or never started here).
		 */
		public boolean finish(ColumnKey key, H handle) {
			return running.remove(key, handle);
		}

		/** True if a job of {@code key} is running. */
		public boolean isRunning(ColumnKey key) {
			return running.containsKey(key);
		}

		/** Number of running jobs. */
		public int size() {
			return running.size();
		}
	}

	/**
	 * Jobs waiting for a thread, handed out nearest first (everything-cubic
	 * step 13): {@link #take} picks the waiting job with the smallest distance,
	 * as the caller measures it at that moment (to the players, who move), and
	 * the one that waited longest among equals. Deduplication stays with
	 * {@link JobTable}: a job is added here once, when it starts.
	 *
	 * <p>Thread-safe: jobs are added on generation threads and taken by the
	 * job threads, off the main thread.
	 *
	 * @param <T> a waiting job
	 */
	public static final class WaitingJobs<T> {

		/** Guarded by this; oldest first. */
		private final List<T> waiting = new ArrayList<>();

		/** Adds {@code job} behind every job waiting. */
		public synchronized void add(T job) {
			waiting.add(Objects.requireNonNull(job, "job"));
			notifyAll();
		}

		/**
		 * Removes and returns the waiting job nearest by {@code distance},
		 * waiting for one if there is none. {@code distance} is asked under this
		 * queue's lock, once per waiting job: it must be quick and take no lock.
		 *
		 * @throws InterruptedException if interrupted while waiting
		 */
		public synchronized T take(ToLongFunction<? super T> distance) throws InterruptedException {
			while (waiting.isEmpty()) {
				wait();
			}
			int best = 0;
			long bestDistance = distance.applyAsLong(waiting.get(0));
			for (int i = 1; i < waiting.size(); i++) {
				long d = distance.applyAsLong(waiting.get(i));
				if (d < bestDistance) {
					best = i;
					bestDistance = d;
				}
			}
			return waiting.remove(best);
		}

		/** Number of waiting jobs. */
		public synchronized int size() {
			return waiting.size();
		}
	}

	/**
	 * The answer of {@link JobTable#startOrJoin}.
	 *
	 * @param handle  the running job's handle
	 * @param started true if this call started it, false if it joined one already running
	 */
	public record Admission<H>(H handle, boolean started) {
	}
}
