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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import org.jspecify.annotations.Nullable;

import net.minecraft.core.SectionPos;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.util.StaticCache2D;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.LightChunk;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkPyramid;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.status.ChunkStatusTasks;
import net.minecraft.world.level.chunk.status.ChunkStep;
import net.minecraft.world.level.chunk.status.WorldGenContext;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.ticks.ProtoChunkTicks;

import io.github.leanderk007.deepworld.core.storage.ColumnKey;
import io.github.leanderk007.deepworld.core.world.ActiveSettings;
import io.github.leanderk007.deepworld.core.world.GenerationJobs;
import io.github.leanderk007.deepworld.core.world.GenerationJobs.Admission;
import io.github.leanderk007.deepworld.core.world.GenerationJobs.Offset;
import io.github.leanderk007.deepworld.core.world.GenerationJobs.Stage;
import io.github.leanderk007.deepworld.core.world.GenerationJobs.WaitingJobs;

/**
 * The generation job of one X/Z (everything-cubic step 13, Q1, Q12): vanilla's pipeline over temporary chunks, never
 * stored, ticketed or kept resident, whose result for the target X/Z becomes its chunk holder's chunk.
 *
 * <p>The job takes structure starts and references from the 2D store ({@link GenerationStore}), builds noise biomes for the
 * 7×7 X/Zs around its target, block biomes and terrain for the 5×5, runs the features of the 3×3 one after the other in
 * {@link GenerationJobs#featureOrder()}, lights the 3×3 with a light engine of its own, spawns the target's mobs, and
 * hands back only the target's chunk with its light. Each stage is vanilla's own step ({@link ChunkPyramid#JOB_PYRAMID}),
 * run with a cache of the job's own holders ({@link JobHolder}). The job never reads the running world's chunks or
 * light: during features its regions read light from an empty engine, as vanilla's regions find no light yet, and the
 * level's points of interest are left alone (only the target's are registered, when it is handed back). So the target's
 * chunk depends on the seed alone, not on the order X/Zs are generated in. Everything else the job built is dropped
 * with it.
 *
 * <p>What the chunk holder does with the result ({@link #generate}): on the main thread the target's points of interest
 * are registered and its light is queued as a stored chunk's is; then vanilla's light steps treat it as lit, and the
 * full step splits it into cubes. Its first save writes every cube, empty ones included, marked generated, and the X/Z's
 * status {@code GENERATED} with them ({@link ChunkStorageBridge}); a chunk that never became full is not saved
 * ({@code ChunkMapMixin}) and its job runs again.
 *
 * <p>PERF: terrain for 25 X/Zs and features for 9 per job, where vanilla builds each once. Biomes and terrain another
 * job built already come as copies from {@link JobTerrainCache}, which leaves the result as it is. Jobs run on their
 * own threads ({@link #setThreads}), which bounds the temporary chunks in memory (a few MB per job, 1 GB); waiting jobs run
 * those a player looks at first, nearest first ({@link GenerationStore#loadRank}), otherwise in the order they were asked for.
 */
public final class GenerationJob {

	/**
	 * Jobs that run at once, on their own threads, unless the world's settings say how many. One where the processor runs no
	 * more than four threads at once: two there make rendering and ticks wait for a turn.
	 */
	public static final int AUTOMATIC_THREADS = automaticThreads(Runtime.getRuntime().availableProcessors());
	/** How many job threads there are to be, and how many there are. */
	private static int threads;
	private static int running;
	/** Jobs waiting for one of the job threads, of every dimension; taken by {@link GenerationStore#loadRank}. */
	private static final WaitingJobs<Waiting> WAITING = new WaitingJobs<>();

	static int automaticThreads(int processors) {
		return processors <= 4 ? 1 : Math.min(4, processors / 2);
	}

	static {
		setThreads(ActiveSettings.server().threads(AUTOMATIC_THREADS, Runtime.getRuntime().availableProcessors()));
	}

	/**
	 * How many jobs run at once from now on, as a world opens ({@code core.world.WorldSettings#threads}). A thread too many
	 * ends after its next job: one is never interrupted, as that would close the files it reads. Any thread.
	 */
	public static synchronized void setThreads(int count) {
		threads = count;
		while (running < count) {
			Thread thread = new Thread(GenerationJob::work, "DeepWorld generation job #" + ++running);
			thread.setDaemon(true);
			// Behind frames, ticks and meshing where the processor is short of cores; where it is not, this changes nothing.
			thread.setPriority(Thread.NORM_PRIORITY - 2);
			thread.start();
		}
	}

	/** Whether a job thread goes on to another job. */
	private static synchronized boolean goesOn() {
		if (running > threads) {
			running--;
			return false;
		}
		return true;
	}

	/** How a job ends that the world's closing stopped: its chunk holders give the step up, unreported. */
	public static final class WorldClosing extends java.util.concurrent.CancellationException {
		WorldClosing() {
			super("the world is closing");
		}
	}

	/** Whether {@code error}, as a chunk holder's step sees it, is a job stopped by the world's closing. Any thread. */
	public static boolean stoppedByClosing(Throwable error) {
		Throwable cause = error instanceof java.util.concurrent.CompletionException && error.getCause() != null ? error.getCause() : error;
		return cause instanceof WorldClosing;
	}

	/** A job waiting for a thread: its work, and where it is. */
	private record Waiting(Runnable work, GenerationStore store, ColumnKey target) {
	}

	/** A job thread: runs the waiting jobs, lowest {@link GenerationStore#loadRank} first, start to end. */
	private static void work() {
		while (goesOn()) {
			Waiting next;
			try {
				next = WAITING.take(waiting -> waiting.store().loadRank(waiting.target()));
			} catch (InterruptedException e) {
				return;
			}
			// The work is CompletableFuture's own task, which hands any failure to the job's future.
			next.work().run();
		}
	}

	/**
	 * What a job hands back: the target's chunk at status {@code SPAWN}, lit, and its light by section Y.
	 *
	 * @param chunk      the target's chunk; its structure starts are pristine (see {@link GenerationStore})
	 * @param blockLight block light layers by section Y, without empty ones
	 * @param skyLight   sky light layers by section Y, without empty ones
	 */
	public record Result(ProtoChunk chunk, Map<Long, DataLayer> blockLight, Map<Long, DataLayer> skyLight) {
	}

	private final WorldGenContext context;
	private final ServerLevel level;
	private final GenerationStore store;
	/** Where the job takes biomes and terrain built before, and offers its own: the dimension's, or one of its own. */
	private final JobTerrainCache terrain;
	private final ChunkPos target;
	private final StaticCache2D<GenerationChunkHolder> cache;
	/** What the job's regions read light from: empty until the 3×3 is lit. Job thread only. */
	private volatile LevelLightEngine regionLight;

	private GenerationJob(WorldGenContext context, GenerationStore store, JobTerrainCache terrain, ChunkPos target) {
		this.context = context;
		this.level = context.level();
		this.store = store;
		this.terrain = terrain;
		this.target = target;
		// An anonymous class, not a lambda: the game jar's bridge for vanilla's int signature leaves Initializer without
		// an abstract method for javac.
		this.cache = StaticCache2D.create(target.x(), target.z(), Stage.STRUCTURE_STARTS.radius(), new StaticCache2D.Initializer<GenerationChunkHolder>() {
			@Override
			public GenerationChunkHolder get(long x, long z) {
				return new JobHolder(new ChunkPos(x, z));
			}
		});
		LightChunkGetter nothing = new LightChunkGetter() {
			@Override
			public @Nullable LightChunk getChunkForLighting(long x, long z) {
				return null;
			}

			@Override
			public BlockGetter getLevel() {
				return level;
			}
		};
		this.regionLight = new LevelLightEngine(nothing, true, level.dimensionType().hasSkyLight());
	}

	/**
	 * The chunk holder's generation step for {@code pos} ({@code ChunkStatusTasks#generateByJob}): starts its X/Z's job or
	 * joins the one running, then lights its chunk as a stored one. Called on a chunk generation thread.
	 */
	public static CompletableFuture<ChunkAccess> generate(WorldGenContext context, ChunkStep step, StaticCache2D<GenerationChunkHolder> chunks,
			ChunkPos pos) {
		GenerationStore store = GenerationStore.of(context.level());
		ColumnKey key = new ColumnKey(pos.x(), pos.z());
		if (!GenerationJobs.fits(key)) {
			return CompletableFuture.failedFuture(new IllegalStateException("the generation job of " + key + " reaches outside the key"));
		}
		Admission<CompletableFuture<Result>> admission = store.jobs().startOrJoin(key, CompletableFuture::new);
		if (admission.started()) {
			CompletableFuture.supplyAsync(() -> new GenerationJob(context, store, store.terrain(), pos).run(), work -> WAITING.add(new Waiting(work, store, key))).whenComplete((result, error) -> {
				store.jobs().finish(key, admission.handle());
				if (error != null && !context.level().getServer().isRunning()) {
					// The world is closing. Its holders still wait for this step, and shutdown unloads them only once it
					// has ended, so it must end. A failure reported now would become a delayed crash of the next world
					// (BlockableEventLoop#relayDelayCrash): the holders give the step up quietly (GenerationChunkHolderMixin).
					admission.handle().completeExceptionally(new WorldClosing());
					return;
				}
				if (error != null) {
					admission.handle().completeExceptionally(error);
				} else {
					admission.handle().complete(result);
				}
			});
		}
		return admission.handle().thenComposeAsync(result -> {
			// Main thread: the level's points of interest and its light engine's queue.
			ServerLevel level = context.level();
			ProtoChunk chunk = result.chunk();
			for (long sectionY : chunk.getLoadedCubeYs()) {
				LevelChunkSection cube = chunk.getLoadedCube(sectionY);
				if (cube != null) {
					level.getPoiManager().checkConsistencyWithBlocks(SectionPos.of(pos, sectionY), cube);
				}
			}
			ThreadedLevelLightEngine light = context.lightEngine();
			if (!result.blockLight().isEmpty() || !result.skyLight().isEmpty()) {
				// As SerializableChunkData#read does for a stored chunk.
				light.retainData(pos, true);
				result.blockLight().forEach((sectionY, layer) -> light.queueSectionData(LightLayer.BLOCK, SectionPos.of(pos, sectionY), layer));
				result.skyLight().forEach((sectionY, layer) -> light.queueSectionData(LightLayer.SKY, SectionPos.of(pos, sectionY), layer));
			}
			return ChunkStatusTasks.initializeLight(context, step, chunks, chunk)
					.thenCompose(lit -> ChunkStatusTasks.light(context, step, chunks, lit));
		}, context.mainThreadExecutor());
	}

	/**
	 * Runs X/Z {@code pos}'s job for {@link CubeRepair}, with no chunk holder: its result is the caller's alone (repairs
	 * have a job table of their own, so a holder's job never shares it). Any thread.
	 */
	static CompletableFuture<Result> runForRepair(WorldGenContext context, ChunkPos pos) {
		GenerationStore store = GenerationStore.of(context.level());
		ColumnKey key = new ColumnKey(pos.x(), pos.z());
		if (!GenerationJobs.fits(key)) {
			return CompletableFuture.failedFuture(new IllegalStateException("the generation job of " + key + " reaches outside the key"));
		}
		Admission<CompletableFuture<Result>> admission = store.repairs().startOrJoin(key, CompletableFuture::new);
		if (admission.started()) {
			CompletableFuture.supplyAsync(() -> new GenerationJob(context, store, store.terrain(), pos).run(), work -> WAITING.add(new Waiting(work, store, key)))
					.whenComplete((result, error) -> {
						store.repairs().finish(key, admission.handle());
						if (error != null) {
							admission.handle().completeExceptionally(error);
						} else {
							admission.handle().complete(result);
						}
					});
			return admission.handle();
		}
		// Joined a repair running: its result is that one's; this caller waits for it and then runs its own.
		return admission.handle().handle((ignored, error) -> null).thenCompose(ignored -> runForRepair(context, pos));
	}

	/**
	 * Runs X/Z {@code pos}'s job for the test mod's same-seed comparison (everything-cubic step 14) on the calling thread,
	 * with no chunk holder and outside the job tables: its result is the caller's alone and nothing is installed. Biomes
	 * and terrain come from the dimension's shared cache ({@code sharedTerrain}), or are all built by the job itself, as
	 * with {@code -Ddeepworld.verifyTerrainCache=true}. Structure starts and references come from the 2D store as for
	 * every job. Off the main thread: it blocks until the job is done.
	 */
	public static Result runForComparison(WorldGenContext context, ChunkPos pos, boolean sharedTerrain) {
		GenerationStore store = GenerationStore.of(context.level());
		if (!GenerationJobs.fits(new ColumnKey(pos.x(), pos.z()))) {
			throw new IllegalArgumentException("the generation job of " + pos + " reaches outside the key");
		}
		JobTerrainCache terrain = sharedTerrain ? store.terrain()
				: new JobTerrainCache(context.level(), context.level().palettedContainerFactory(), 0, true);
		return new GenerationJob(context, store, terrain, pos).run();
	}

	/** The whole job. Job thread. */
	private Result run() {
		if (!level.getServer().isRunning()) {
			throw new java.util.concurrent.CancellationException("the world is closing");
		}
		ColumnKey key = new ColumnKey(target.x(), target.z());
		JobTerrainCache shared = terrain;
		List<ColumnKey> terrainArea = GenerationJobs.area(key, Stage.TERRAIN);
		for (ColumnKey around : GenerationJobs.area(key, Stage.STRUCTURE_REFERENCES)) {
			// What another job built here already, as a copy of its own (PERF); the same as building it again.
			ChunkStatus needed = terrainArea.contains(around) ? ChunkStatus.TERRAIN : ChunkStatus.NOISE_BIOMES;
			ProtoChunk copy = shared.take(around, needed);
			if (copy == null && needed == ChunkStatus.TERRAIN) {
				copy = shared.take(around, ChunkStatus.NOISE_BIOMES);
			}
			if (copy != null) {
				holder(around).adopt(copy);
			} else {
				holder(around).setReferences();
			}
		}
		for (ColumnKey around : GenerationJobs.area(key, Stage.NOISE_BIOMES)) {
			JobHolder holder = holder(around);
			if (!holder.reached.isOrAfter(ChunkStatus.NOISE_BIOMES)) {
				holder.apply(ChunkStatus.NOISE_BIOMES);
				shared.offer(around, ChunkStatus.NOISE_BIOMES, holder.chunk());
			}
		}
		for (ColumnKey around : GenerationJobs.area(key, Stage.BIOMES)) {
			JobHolder holder = holder(around);
			if (!holder.reached.isOrAfter(ChunkStatus.BIOMES)) {
				holder.apply(ChunkStatus.BIOMES);
			}
		}
		for (ColumnKey around : terrainArea) {
			JobHolder holder = holder(around);
			if (!holder.reached.isOrAfter(ChunkStatus.TERRAIN)) {
				holder.apply(ChunkStatus.TERRAIN);
				shared.offer(around, ChunkStatus.TERRAIN, holder.chunk());
			}
		}
		List<JobHolder> features = new ArrayList<>();
		for (Offset offset : GenerationJobs.featureOrder()) {
			JobHolder holder = holder(new ColumnKey(target.x() + offset.dx(), target.z() + offset.dz()));
			holder.apply(ChunkStatus.FEATURES);
			features.add(holder);
		}
		Lighting lighting = new Lighting(Stage.FEATURES.radius());
		LevelLightEngine engine = new LevelLightEngine(lighting, true, level.dimensionType().hasSkyLight());
		lighting.light(engine, features);

		JobHolder center = holder(key);
		ProtoChunk chunk = center.chunk();
		chunk.setLightCorrect(true);
		chunk.setPersistedStatus(ChunkStatus.LIGHT);
		center.reached = ChunkStatus.LIGHT;
		regionLight = engine;
		center.apply(ChunkStatus.SPAWN);
		// Pristine starts: the job's own copies remember what their pieces placed around the target.
		chunk.setAllStarts(store.starts(target));

		Map<Long, DataLayer> blockLight = new LinkedHashMap<>();
		Map<Long, DataLayer> skyLight = new LinkedHashMap<>();
		for (long sectionY : engine.getLightSectionYsInColumn(target)) {
			SectionPos pos = SectionPos.of(target, sectionY);
			DataLayer block = engine.getLayerListener(LightLayer.BLOCK).getDataLayerData(pos);
			DataLayer sky = engine.getLayerListener(LightLayer.SKY).getDataLayerData(pos);
			if (block != null && !block.isEmpty()) {
				blockLight.put(sectionY, block.copy());
			}
			if (sky != null && !sky.isEmpty()) {
				skyLight.put(sectionY, sky.copy());
			}
		}
		return new Result(chunk, blockLight, skyLight);
	}

	/** How far from the target a stage writes biomes or blocks; the chunks farther out only hold structure starts. */
	private static final int BUILT_RADIUS = Math.max(Stage.NOISE_BIOMES.radius(), Stage.STRUCTURE_REFERENCES.radius());

	/** The empty sections of the first chunk made beyond {@link #BUILT_RADIUS}, shared by the others there, most of a job's: nothing writes to them. */
	private volatile LevelChunkSection @Nullable [] emptySections;

	private JobHolder holder(ColumnKey key) {
		return (JobHolder) cache.get(key.cx(), key.cz());
	}

	/**
	 * A holder of the job: its X/Z's temporary chunk, made with its structure starts when a region first asks for it,
	 * and the stage the job has run there. Job thread, and the vanilla generation threads a stage hands work to; the
	 * stages run one after the other.
	 */
	private final class JobHolder extends GenerationChunkHolder {

		/** Written holding this holder's lock; read without it, as every block a stage reads or writes asks for it. */
		private volatile @Nullable ProtoChunk chunk;
		private volatile ChunkStatus reached = ChunkStatus.STRUCTURE_STARTS;

		JobHolder(ChunkPos pos) {
			super(pos);
		}

		ProtoChunk chunk() {
			ProtoChunk known = chunk;
			return known != null ? known : makeChunk();
		}

		private synchronized ProtoChunk makeChunk() {
			if (chunk == null) {
				boolean onlyStarts = Math.max(Math.abs(pos.x() - target.x()), Math.abs(pos.z() - target.z())) > BUILT_RADIUS;
				// Without sections (null) the chunk makes empty ones of its own.
				ProtoChunk made = new ProtoChunk(pos, UpgradeData.EMPTY, onlyStarts ? emptySections : null, new ProtoChunkTicks<>(),
						new ProtoChunkTicks<>(), level, level.palettedContainerFactory(), null);
				if (onlyStarts && emptySections == null) {
					emptySections = made.getSections();
				}
				made.setAllStarts(store.starts(pos));
				made.setPersistedStatus(ChunkStatus.STRUCTURE_STARTS);
				chunk = made;
			}
			return chunk;
		}

		void setReferences() {
			ProtoChunk made = chunk();
			made.setAllReferences(store.references(pos));
			made.setPersistedStatus(ChunkStatus.STRUCTURE_REFERENCES);
			reached = ChunkStatus.STRUCTURE_REFERENCES;
		}

		/**
		 * Takes {@code copy}, this X/Z's proto data at its status from {@link JobTerrainCache}, in place of building it, with
		 * structure starts and references from the 2D store as {@link #chunk} and {@link #setReferences} set them.
		 */
		synchronized void adopt(ProtoChunk copy) {
			copy.setAllStarts(store.starts(pos));
			copy.setAllReferences(store.references(pos));
			chunk = copy;
			reached = copy.getPersistedStatus();
		}

		/** Runs vanilla's step to {@code status} here; the stages before it ran wherever it needs them. */
		void apply(ChunkStatus status) {
			ProtoChunk made = chunk();
			ChunkAccess result = ChunkPyramid.JOB_PYRAMID.getStepTo(status).apply(context, cache, made).join();
			if (result != made) {
				throw new IllegalStateException("generation step " + status + " at " + pos + " handed back another chunk");
			}
			reached = status;
		}

		@Override
		public @Nullable ChunkAccess getChunkIfPresentUnchecked(ChunkStatus status) {
			return reached.isOrAfter(status) ? chunk() : null;
		}

		@Override
		public @Nullable ChunkAccess getChunkIfPresent(ChunkStatus status) {
			return getChunkIfPresentUnchecked(status);
		}

		/** What a neighbour's block biomes read this X/Z's noise biomes from ({@code ChunkStatusTasks#upscaleBiomes}). */
		@Override
		public ChunkAccess getLatestChunk() {
			return chunk();
		}

		@Override
		public LevelLightEngine getGenerationLightEngine() {
			return regionLight;
		}

		@Override
		protected void addSaveDependency(CompletableFuture<?> sync) {
			// never saved
		}

		@Override
		public int getTicketLevel() {
			return 0;
		}

		@Override
		public int getQueueLevel() {
			return 0;
		}
	}

	/** The job's light: the chunks within {@code radius} of the target, none outside. Job thread. */
	private final class Lighting implements LightChunkGetter {

		private final int radius;

		Lighting(int radius) {
			this.radius = radius;
		}

		@Override
		public @Nullable LightChunk getChunkForLighting(long x, long z) {
			if (Math.abs(x - target.x()) > radius || Math.abs(z - target.z()) > radius) {
				return null;
			}
			JobHolder holder = (JobHolder) cache.get(x, z);
			return holder.reached.isOrAfter(ChunkStatus.FEATURES) ? holder.chunk() : null;
		}

		@Override
		public BlockGetter getLevel() {
			return level;
		}

		/**
		 * Lights {@code chunks} as vanilla's light steps do (ThreadedLevelLightEngine#initializeLight, #lightChunk), all
		 * of them first initialised, then all propagated, so that light crosses between them.
		 */
		void light(LevelLightEngine engine, List<JobHolder> chunks) {
			for (JobHolder holder : chunks) {
				ProtoChunk chunk = holder.chunk();
				chunk.initializeLightSources();
				for (long sectionY : chunk.getLoadedCubeYs()) {
					LevelChunkSection cube = chunk.getLoadedCube(sectionY);
					if (cube != null && !cube.hasOnlyAir()) {
						engine.updateSectionStatus(SectionPos.of(holder.getPos(), sectionY), false);
					}
				}
			}
			engine.runLightUpdates();
			for (JobHolder holder : chunks) {
				engine.setLightEnabled(holder.getPos(), false);
				engine.retainData(holder.getPos(), false);
			}
			for (JobHolder holder : chunks) {
				engine.propagateLightSources(holder.getPos());
			}
			do {
				engine.runLightUpdates();
			} while (engine.hasLightWork());
		}
	}
}
