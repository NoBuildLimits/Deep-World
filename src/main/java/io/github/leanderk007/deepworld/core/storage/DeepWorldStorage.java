/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.core.storage;

import io.github.leanderk007.deepworld.core.coord.DeepPos;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The storage of one kind of data ({@link StoredData}) of exactly one dimension
 * folder, in storage format 7: one {@link SectionStorage} in which every
 * 16×16×16 section (cube) is stored on its own, and for chunks one
 * {@link ColumnStorage} for the 2D data of each X/Z. For chunks that is
 * {@code region3d/} and {@code columns/}; entities and points of interest have
 * a section folder each and no 2D data. A cube exists exactly when its slot in
 * its region file header does: no file lists the cubes of an X/Z. Exactly one
 * instance may own a set of folders at a time.
 *
 * <h2>Threading</h2>
 * Nothing here runs on the caller's thread except bookkeeping. There are two
 * private daemon threads:
 * <ul>
 *   <li>the <em>encode</em> thread runs the payload supplier of a write. The
 *       supplier may block (vanilla's waits for chunk serialisation), so it is
 *       kept off the I/O thread;
 *   <li>the <em>I/O</em> thread is the only thread that touches the two
 *       storages and the disk. It never waits for anything outside this class.
 * </ul>
 * Thread-safety argument: both executors are single threads, so writes are
 * encoded and stored in submission order; the storages and the set of cubes
 * waiting to be removed are confined to the I/O thread (the storages are
 * {@code synchronized} besides); the only shared state is the {@code pending}
 * map (concurrent), and the {@code closed} and {@code failure} fields
 * (volatile). A read at an X/Z with a write still on its way waits for that
 * write without blocking any thread, so a read always sees every write
 * submitted before it.
 *
 * <h2>Commit order</h2>
 * Cubes are stored before the 2D data of their X/Z and flushed before any 2D
 * file ({@link ColumnStorage.BeforeWriteOut}), so 2D data on disk implies that
 * the cubes written with it are on disk.
 *
 * <h2>Cubes that are no longer there</h2>
 * A write says which cubes of its X/Z it leaves as stored
 * ({@link CubeWrites#kept}); every other stored cube of the X/Z that it does not
 * write is no longer there. Such cubes are hidden from reads at once and
 * removed from the files only once the write is on disk, so that a crash in
 * between finds the old state or both, never neither.
 *
 * <h2>Disk flush</h2>
 * Writes land in the write-back caches. A one-shot flush is scheduled
 * {@code flushDelayMillis} (default 30 s) after the first write that dirties
 * the caches. This is a disk flush only; it does not decide when chunks are
 * saved.
 *
 * <h2>Fail-closed latch</h2>
 * After any read, decode or write failure every later write on this dimension
 * returns a failed future. Vanilla answers a failed chunk read by generating a
 * fresh chunk, and the latch is what stops that chunk from being stored over
 * the data that could not be read.
 *
 * <p>SAVE: storage format 7. Plain Java, no Minecraft or loader dependency.
 */
public final class DeepWorldStorage implements AutoCloseable {

	/** Default delay of the disk flush after the first dirtying write. */
	public static final long DEFAULT_FLUSH_DELAY_MILLIS = 30_000L;

	/**
	 * What one save of an X/Z stores: cubes, each on its own, and the X/Z's 2D data.
	 *
	 * @param cubes      the cube payloads to store, by section Y
	 * @param kept       section Ys of cubes this save leaves as stored: never written over, never removed. Every
	 *                   other stored cube of the X/Z that is not in {@code cubes} is no longer there afterwards.
	 * @param columnData the X/Z's 2D data: required for a kind with 2D data ({@link StoredData#hasColumnData}),
	 *                   {@code null} for one without
	 */
	public record CubeWrites(Map<Long, byte[]> cubes, java.util.Set<Long> kept, byte[] columnData) {
		public CubeWrites {
			cubes = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(cubes));
			kept = java.util.Set.copyOf(kept);
		}
	}

	/** The cubes of the X/Z being read. Valid only inside the assembler call. */
	public interface Cubes {
		/** The section Ys of the stored cubes, ascending. */
		long[] ys() throws IOException;

		/** A copy of the payload of the cube at {@code sectionY}, or {@code null} if none is stored. */
		byte[] read(long sectionY) throws IOException;
	}

	/** Turns what is stored at an X/Z into the caller's form. Runs on the I/O thread. */
	@FunctionalInterface
	public interface Assembler<T> {
		/**
		 * @param columnData the X/Z's 2D data, or {@code null} if none is stored (always for a kind without 2D data)
		 * @param cubes      its cubes
		 */
		T assemble(byte[] columnData, Cubes cubes) throws IOException;
	}

	private final Path root;
	private final StoredData data;
	/** I/O thread only: cubes no longer there, hidden from reads, removed from the files once the writes before are on disk. */
	private final java.util.Set<DeepPos> removeAfterFlush = new java.util.LinkedHashSet<>();
	/**
	 * How many X/Zs {@link #storedYs} remembers: eight bytes per stored cube each (a few hundred bytes for an X/Z of
	 * vanilla's height), and about the columns a player at vanilla's largest view distance keeps loaded.
	 */
	private static final int KNOWN_COLUMNS = 4096;
	/**
	 * I/O thread only (everything-cubic step 11). The section Ys of the cubes stored at recently used X/Zs, ascending, as
	 * the region file headers have them less the cubes hidden as no longer there; every store keeps its X/Z's entry up to
	 * date. Looking them up in the headers loads every region file in the X/Z's vertical stack, and since every cube that
	 * leaves memory brings a save of its X/Z, that is done once per X/Z here, not once per save. An X/Z that falls out of
	 * this bounded cache is looked up in the headers again.
	 */
	private final Map<ColumnKey, long[]> storedYs = new LinkedHashMap<>(256, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<ColumnKey, long[]> eldest) {
			return size() > KNOWN_COLUMNS;
		}
	};
	private final SectionStorage sections;
	/** {@code null} for a kind without 2D data. */
	private final ColumnStorage columns;
	private final long flushDelayMillis;
	private final ExecutorService encodeExecutor;
	private final ScheduledThreadPoolExecutor ioExecutor;
	private final ConcurrentHashMap<ColumnKey, CompletableFuture<Void>> pending = new ConcurrentHashMap<>();
	private volatile boolean closed;
	/** Done once {@link #close} has brought everything to disk; failed if it could not. */
	private final CompletableFuture<Void> closedOnDisk = new CompletableFuture<>();
	private volatile Throwable failure;
	private volatile Consumer<Throwable> failureListener = t -> { };
	/** Touched on the I/O thread only. */
	private boolean flushScheduled;

	/** Opens the chunk storage of the dimension folder {@code dimensionRoot} with default settings. */
	public DeepWorldStorage(Path dimensionRoot) {
		this(dimensionRoot, StoredData.CHUNKS);
	}

	/**
	 * Opens the storage of one kind of data of the dimension folder {@code dimensionRoot} with default
	 * settings. Every chunk and section position given to this storage is the game's, and is also the
	 * key position it is stored under.
	 */
	public DeepWorldStorage(Path dimensionRoot, StoredData data) {
		this(dimensionRoot, data, SectionStorage.DEFAULT_MAX_CACHED_REGIONS, ColumnStorage.DEFAULT_MAX_CACHED_REGIONS,
				DEFAULT_FLUSH_DELAY_MILLIS);
	}

	/**
	 * @param maxCachedRegions cache size of each of the two storages, in files (at least 1)
	 * @param flushDelayMillis delay of the one-shot disk flush (at least 1)
	 */
	public DeepWorldStorage(Path dimensionRoot, int maxCachedRegions, long flushDelayMillis) {
		this(dimensionRoot, StoredData.CHUNKS, maxCachedRegions, flushDelayMillis);
	}

	/**
	 * @param data             which kind of data, and so which pair of folders
	 * @param maxCachedRegions cache size of each of the two storages, in files (at least 1)
	 * @param flushDelayMillis delay of the one-shot disk flush (at least 1)
	 */
	public DeepWorldStorage(Path dimensionRoot, StoredData data, int maxCachedRegions, long flushDelayMillis) {
		this(dimensionRoot, data, maxCachedRegions, maxCachedRegions, flushDelayMillis);
	}

	/**
	 * The two caches are sized apart: an X/Z of a tall world lies in one 2D file but in up to 16
	 * section files, so the section cache needs room for many more files (see {@link SectionStorage}).
	 */
	private DeepWorldStorage(Path dimensionRoot, StoredData data, int maxCachedSectionRegions, int maxCachedColumnRegions,
			long flushDelayMillis) {
		if (flushDelayMillis < 1) {
			throw new IllegalArgumentException("flushDelayMillis must be at least 1");
		}
		this.root = dimensionRoot;
		this.data = data;
		this.sections = new SectionStorage(dimensionRoot, data.sectionDirectory(), maxCachedSectionRegions);
		this.columns = data.hasColumnData() ? new ColumnStorage(dimensionRoot, data.columnDirectory(), maxCachedColumnRegions) : null;
		if (this.columns != null) {
			this.columns.setBeforeWriteOut(this.sections::flush);
		}
		this.flushDelayMillis = flushDelayMillis;
		String name = data == StoredData.CHUNKS ? "" + dimensionRoot.getFileName() : data.label() + " " + dimensionRoot.getFileName();
		this.encodeExecutor = Executors.newSingleThreadExecutor(daemon("DeepWorld encode " + name));
		this.ioExecutor = new ScheduledThreadPoolExecutor(1, daemon("DeepWorld I/O " + name));
		// Without this, shutdown would wait for a flush tick that close() makes redundant.
		this.ioExecutor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
	}

	private static ThreadFactory daemon(String name) {
		return runnable -> {
			Thread thread = new Thread(runnable, name);
			thread.setDaemon(true);
			return thread;
		};
	}

	/** The dimension folder this storage owns. */
	public Path root() {
		return root;
	}

	/** Which kind of data this storage holds. */
	public StoredData data() {
		return data;
	}

	/** The column of the chunk {@code (chunkX, chunkZ)}; throws if it lies outside the key's range. */
	private static ColumnKey columnKey(long chunkX, long chunkZ) {
		return new ColumnKey(chunkX, chunkZ);
	}

	/** Called (on whichever thread notices) the first time the latch trips. For logging. */
	public void setFailureListener(Consumer<Throwable> listener) {
		this.failureListener = listener == null ? t -> { } : listener;
	}

	/** The failure that tripped the latch, or {@code null} while the storage is healthy. */
	public Throwable failure() {
		return failure;
	}

	/**
	 * Trips the fail-closed latch. For callers that detect a failure this class
	 * cannot see, such as a column that decodes to nonsense. Thread-safe.
	 */
	public void fail(Throwable cause) {
		boolean first;
		synchronized (this) {
			first = failure == null;
			if (first) {
				failure = cause;
			}
		}
		if (first) {
			failureListener.accept(cause);
		}
	}

	/**
	 * Stores one save of the X/Z {@code (chunkX, chunkZ)}. {@code payloadSupplier} runs on the encode
	 * thread and may block. The future completes once the data is in the write-back caches (not yet on
	 * disk) and fails on any error; this method itself never throws.
	 */
	public CompletableFuture<Void> write(long chunkX, long chunkZ, Supplier<CubeWrites> payloadSupplier) {
		ColumnKey key;
		try {
			key = columnKey(chunkX, chunkZ);
		} catch (IllegalArgumentException e) {
			return CompletableFuture.failedFuture(e);
		}
		CompletableFuture<Void> refused = refusal();
		if (refused != null) {
			return refused;
		}
		CompletableFuture<Void> result;
		try {
			result = CompletableFuture.supplyAsync(payloadSupplier, encodeExecutor)
					.thenAcceptAsync(payload -> store(key, payload), ioExecutor);
		} catch (RejectedExecutionException e) {
			return CompletableFuture.failedFuture(new DeepWorldStorageError("DeepWorld storage of '" + root + "' is closed", e));
		}
		pending.put(key, result);
		result.whenComplete((ok, error) -> pending.remove(key, result));
		return result;
	}

	/**
	 * Stores one cube on its own and leaves every other cube of its X/Z as stored (everything-cubic step 18: entities and
	 * points of interest are saved per cube). {@code payloadSupplier} runs on the encode thread and may block; a
	 * {@code null} payload means the cube is no longer there. Ordered with the other writes of the X/Z, as {@link #write}.
	 * Only for a kind without 2D data; for chunks the future fails. Never throws.
	 */
	public CompletableFuture<Void> writeCube(long chunkX, long sectionY, long chunkZ, Supplier<byte[]> payloadSupplier) {
		ColumnKey key;
		try {
			key = columnKey(chunkX, chunkZ);
			sectionPos(key, sectionY);
		} catch (IllegalArgumentException e) {
			return CompletableFuture.failedFuture(e);
		}
		if (columns != null) {
			return CompletableFuture.failedFuture(new IllegalStateException("a save of chunks needs the 2D data"));
		}
		CompletableFuture<Void> refused = refusal();
		if (refused != null) {
			return refused;
		}
		CompletableFuture<Void> result;
		try {
			result = CompletableFuture.supplyAsync(payloadSupplier, encodeExecutor)
					.thenAcceptAsync(payload -> storeCube(key, sectionY, payload), ioExecutor);
		} catch (RejectedExecutionException e) {
			return CompletableFuture.failedFuture(new DeepWorldStorageError("DeepWorld storage of '" + root + "' is closed", e));
		}
		pending.put(key, result);
		result.whenComplete((ok, error) -> pending.remove(key, result));
		return result;
	}

	/** I/O thread. One cube of {@code key}, every other stored cube there kept ({@link #writeCube}). */
	private void storeCube(ColumnKey key, long sectionY, byte[] payload) {
		java.util.Set<Long> kept = new java.util.HashSet<>();
		try {
			for (long storedY : storedYsAt(key)) {
				if (storedY != sectionY) {
					kept.add(storedY);
				}
			}
		} catch (IOException | RuntimeException e) {
			throw failed("Could not store cube " + sectionY + " of " + key + " in '" + root + "'", e);
		}
		store(key, new CubeWrites(payload == null ? Map.of() : Map.of(sectionY, payload), kept, null));
	}

	/**
	 * Changes only the 2D data of the X/Z {@code (chunkX, chunkZ)}, leaving its cubes as they are (everything-cubic
	 * step 13: a generation job stores the structure starts and references of an X/Z it has no cubes for). On the I/O
	 * thread, after any write of the X/Z on its way, {@code update} gets the stored 2D data ({@code null} if none) and
	 * returns the new 2D data, or {@code null} to leave it as it is; it must not block. A later read sees the change.
	 * Never throws: failures (the update's too) trip the latch and fail the returned future.
	 *
	 * @throws IllegalStateException in the returned future, for a kind without 2D data
	 */
	public CompletableFuture<Void> updateColumnData(long chunkX, long chunkZ, java.util.function.UnaryOperator<byte[]> update) {
		ColumnKey key;
		try {
			key = columnKey(chunkX, chunkZ);
		} catch (IllegalArgumentException e) {
			return CompletableFuture.failedFuture(e);
		}
		if (columns == null) {
			return CompletableFuture.failedFuture(new IllegalStateException("the " + data.label() + " have no 2D data"));
		}
		CompletableFuture<Void> refused = refusal();
		if (refused != null) {
			return refused;
		}
		CompletableFuture<Void> result;
		try {
			result = afterPendingWrite(key).thenAcceptAsync(ignored -> storeColumnData(key, update), ioExecutor);
		} catch (RejectedExecutionException e) {
			return CompletableFuture.failedFuture(new DeepWorldStorageError("DeepWorld storage of '" + root + "' is closed", e));
		}
		pending.put(key, result);
		result.whenComplete((ok, error) -> pending.remove(key, result));
		return result;
	}

	/** I/O thread. The 2D data of {@code key} only, as {@link #updateColumnData} says. */
	private void storeColumnData(ColumnKey key, java.util.function.UnaryOperator<byte[]> update) {
		Throwable earlier = failure;
		if (earlier != null) {
			throw new DeepWorldStorageError("DeepWorld storage of '" + root
					+ "' refuses all writes after an earlier failure: " + earlier, earlier);
		}
		try {
			byte[] after = update.apply(columns.read(key));
			if (after == null) {
				return;
			}
			columns.write(key, after);
		} catch (IOException | RuntimeException | DeepWorldStorageError e) {
			throw failed("Could not store the 2D data of " + key + " in '" + root + "'", e);
		}
		scheduleFlush();
	}

	/** How many section region files were loaded from disk so far. For tests; any thread (the storage is synchronised). */
	int sectionRegionLoads() {
		return sections.regionLoads();
	}

	/** How many X/Zs have a write on its way: accepted by {@link #write}, not yet in the write-back caches. */
	public int writesOnTheirWay() {
		return pending.size();
	}

	/**
	 * Blocks the caller until fewer than {@code max} X/Zs have a write on its way. For a caller
	 * that hands over chunks faster than they can be encoded and that holds each chunk's data in
	 * memory until then: without a bound, saving a whole world at once keeps every chunk's data
	 * alive at the same time. Returns at once if the storage is closed. Must not be called from
	 * the encode or the I/O thread (it would wait for itself); any other thread may.
	 */
	public void awaitWritesOnTheirWayBelow(int max) {
		if (max < 1) {
			throw new IllegalArgumentException("max must be at least 1");
		}
		while (!closed && pending.size() >= max) {
			CompletableFuture<?>[] waiting = pending.values().toArray(new CompletableFuture<?>[0]);
			if (waiting.length < max) {
				return;
			}
			try {
				// Any one of them finishing may be enough; the timeout only guards against a missed wake-up.
				CompletableFuture.anyOf(waiting).get(1, TimeUnit.SECONDS);
			} catch (ExecutionException | java.util.concurrent.TimeoutException e) {
				// a failed write has left the map as well; look again
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return;
			}
		}
	}

	/** A failed future if writes are refused, else {@code null}. */
	private CompletableFuture<Void> refusal() {
		if (closed) {
			return CompletableFuture.failedFuture(new DeepWorldStorageError("DeepWorld storage of '" + root + "' is closed"));
		}
		Throwable cause = failure;
		if (cause != null) {
			return CompletableFuture.failedFuture(new DeepWorldStorageError("DeepWorld storage of '" + root
					+ "' refuses all writes after an earlier failure, so that stored data is not overwritten: " + cause, cause));
		}
		return null;
	}

	/** I/O thread. Cubes first, the 2D data last, the cubes no longer there hidden. */
	private void store(ColumnKey key, CubeWrites payload) {
		// Checked again here: a failure may have happened while this write was queued.
		Throwable earlier = failure;
		if (earlier != null) {
			throw new DeepWorldStorageError("DeepWorld storage of '" + root
					+ "' refuses all writes after an earlier failure: " + earlier, earlier);
		}
		if ((payload.columnData() != null) != (columns != null)) {
			throw failed("Could not store " + key + " in '" + root + "'", new IllegalArgumentException(
					columns != null ? "a save of chunks needs the 2D data" : "the " + data.label() + " have no 2D data"));
		}
		// Resolve every position before changing anything, so a coordinate outside
		// the addressable range fails the write without a partial store.
		Map<DeepPos, byte[]> resolved = new LinkedHashMap<>();
		for (Map.Entry<Long, byte[]> entry : payload.cubes().entrySet()) {
			resolved.put(sectionPos(key, entry.getKey()), entry.getValue());
		}
		try {
			java.util.List<DeepPos> noLongerThere = new java.util.ArrayList<>();
			java.util.TreeSet<Long> after = new java.util.TreeSet<>(payload.cubes().keySet());
			for (long sectionY : storedYsAt(key)) {
				if (!payload.cubes().containsKey(sectionY) && !payload.kept().contains(sectionY)) {
					noLongerThere.add(sectionPos(key, sectionY));
				} else {
					after.add(sectionY);
				}
			}
			for (Map.Entry<DeepPos, byte[]> entry : resolved.entrySet()) {
				sections.write(entry.getKey(), entry.getValue());
				removeAfterFlush.remove(entry.getKey()); // there again before it was removed
			}
			if (columns != null) {
				columns.write(key, payload.columnData());
			}
			removeAfterFlush.addAll(noLongerThere);
			storedYs.put(key, after.stream().mapToLong(Long::longValue).toArray());
		} catch (IOException | RuntimeException | DeepWorldStorageError e) {
			storedYs.remove(key); // looked up in the headers again (after a failure every write is refused anyway)
			throw failed("Could not store " + key + " in '" + root + "'", e);
		}
		scheduleFlush();
	}

	/** I/O thread. Schedules the one-shot disk flush after a write that dirtied the caches, unless one is scheduled. */
	private void scheduleFlush() {
		if (!flushScheduled && !ioExecutor.isShutdown()) {
			flushScheduled = true;
			try {
				ioExecutor.schedule(this::flushTick, flushDelayMillis, TimeUnit.MILLISECONDS);
			} catch (RejectedExecutionException e) {
				flushScheduled = false; // closing: close() flushes
			}
		}
	}

	/** I/O thread. */
	private void flushTick() {
		flushScheduled = false;
		try {
			flushNow();
		} catch (DeepWorldStorageError e) {
			// Already recorded by the latch; nothing may escape into the scheduler.
		}
	}

	/** I/O thread. Cubes before 2D data, then the cubes no longer there. */
	private void flushNow() {
		try {
			sections.flush();
			if (columns != null) {
				columns.flush();
			}
			removeNoLongerThere();
		} catch (IOException | RuntimeException | DeepWorldStorageError e) {
			throw failed("Could not flush '" + root + "' to disk", e);
		}
	}

	/**
	 * I/O thread, right after everything written so far is on disk: the cubes no longer there may go,
	 * and their removal is flushed at once. A crash before that brings them back beside what replaced
	 * them (an entity twice, which the game refuses to add a second time), never loses anything.
	 */
	private void removeNoLongerThere() throws IOException {
		if (removeAfterFlush.isEmpty()) {
			return;
		}
		for (DeepPos pos : removeAfterFlush) {
			sections.remove(pos);
		}
		removeAfterFlush.clear();
		sections.flush();
	}

	private DeepWorldStorageError failed(String message, Throwable cause) {
		// An assembler may already throw the right type; it still has to trip the latch.
		DeepWorldStorageError error = cause instanceof DeepWorldStorageError already
				? already
				: new DeepWorldStorageError(message + ": " + cause, cause);
		fail(error);
		return error;
	}

	/**
	 * I/O thread. The section Ys of the cubes stored at {@code key}, ascending, without those no longer there; from
	 * {@link #storedYs}, or from the region file headers once if it does not know the X/Z. Not to be changed by the caller.
	 */
	private long[] storedYsAt(ColumnKey key) throws IOException {
		long[] known = storedYs.get(key);
		if (known != null) {
			return known;
		}
		long[] stored = sections.cubeYsAt(key.cx(), key.cz());
		int n = 0;
		for (long sectionY : stored) {
			if (!removeAfterFlush.contains(sectionPos(key, sectionY))) {
				stored[n++] = sectionY;
			}
		}
		long[] ys = java.util.Arrays.copyOf(stored, n);
		storedYs.put(key, ys);
		return ys;
	}

	/** The cube at section Y {@code sectionY} of the X/Z {@code key}, as the key position of its lowest corner. */
	private static DeepPos sectionPos(ColumnKey key, long sectionY) {
		if (sectionY < Math.floorDiv(DeepPos.MIN_VERTICAL, RegionKey.SECTION_SIZE)
				|| sectionY > Math.floorDiv(DeepPos.MAX_VERTICAL, RegionKey.SECTION_SIZE)) {
			throw new IllegalArgumentException("section Y out of range: " + sectionY);
		}
		return new DeepPos(key.cx() * ColumnKey.COLUMN_SIZE, sectionY * RegionKey.SECTION_SIZE,
				key.cz() * ColumnKey.COLUMN_SIZE);
	}

	/**
	 * Reads what is stored at the X/Z {@code (chunkX, chunkZ)}: the assembler runs on the I/O thread
	 * with its 2D data ({@code null} if none) and its cubes, and its result completes the future. Any
	 * failure, the assembler's included, trips the latch and fails the future with a
	 * {@link DeepWorldStorageError}. Never throws.
	 */
	public <T> CompletableFuture<T> read(long chunkX, long chunkZ, Assembler<T> assembler) {
		ColumnKey key;
		try {
			key = columnKey(chunkX, chunkZ);
		} catch (IllegalArgumentException e) {
			return CompletableFuture.failedFuture(e);
		}
		try {
			return afterPendingWrite(key).thenApplyAsync(ignored -> load(key, assembler), ioExecutor);
		} catch (RejectedExecutionException e) {
			return CompletableFuture.failedFuture(new DeepWorldStorageError("DeepWorld storage of '" + root + "' is closed", e));
		}
	}

	/**
	 * Reads one cube on its own: its payload, or empty if it is not stored. Waits, as {@link #read}
	 * does, for a write at its X/Z that is still on its way; the X/Z's 2D data is not read. Failures
	 * trip the latch as in {@link #read}. Never throws.
	 */
	public CompletableFuture<Optional<byte[]>> readCube(long chunkX, long sectionY, long chunkZ) {
		ColumnKey key;
		DeepPos pos;
		try {
			key = columnKey(chunkX, chunkZ);
			pos = sectionPos(key, sectionY);
		} catch (IllegalArgumentException e) {
			return CompletableFuture.failedFuture(e);
		}
		try {
			return afterPendingWrite(key).thenApplyAsync(ignored -> {
				try {
					return Optional.ofNullable(removeAfterFlush.contains(pos) ? null : sections.read(pos));
				} catch (IOException | RuntimeException | DeepWorldStorageError e) {
					throw failed("Could not read cube " + sectionY + " of " + key + " from '" + root + "'", e);
				}
			}, ioExecutor);
		} catch (RejectedExecutionException e) {
			return CompletableFuture.failedFuture(new DeepWorldStorageError("DeepWorld storage of '" + root + "' is closed", e));
		}
	}

	/** Completes, never exceptionally, once the write at {@code key} that is on its way (if any) is done. */
	private CompletableFuture<Void> afterPendingWrite(ColumnKey key) {
		// Wait (without blocking a thread) for a write of the same X/Z that is still on its way.
		CompletableFuture<Void> before = pending.get(key);
		return before == null ? CompletableFuture.completedFuture(null) : before.handle((ok, error) -> null);
	}

	/**
	 * Reads only the 2D data of an X/Z as it is stored right now, or empty if none is. Unlike
	 * {@link #read} this does not wait for a write that is still being encoded, so it may return the
	 * data from before that write. That makes it safe to wait for from any thread, including the
	 * threads a pending write itself depends on. For callers that only look something up, such as
	 * vanilla's structure checks. Failures trip the latch as in {@link #read}. Never throws; for a kind
	 * without 2D data the future fails.
	 */
	public CompletableFuture<Optional<byte[]>> peekColumnData(long chunkX, long chunkZ) {
		ColumnKey key;
		try {
			key = columnKey(chunkX, chunkZ);
		} catch (IllegalArgumentException e) {
			return CompletableFuture.failedFuture(e);
		}
		if (columns == null) {
			return CompletableFuture.failedFuture(new IllegalStateException("the " + data.label() + " have no 2D data"));
		}
		try {
			return CompletableFuture.supplyAsync(() -> load(key, (columnData, cubes) -> Optional.ofNullable(columnData)), ioExecutor);
		} catch (RejectedExecutionException e) {
			return CompletableFuture.failedFuture(new DeepWorldStorageError("DeepWorld storage of '" + root + "' is closed", e));
		}
	}

	/** I/O thread. The cubes waiting to be removed are not there any more. */
	private <T> T load(ColumnKey key, Assembler<T> assembler) {
		try {
			byte[] columnData = columns == null ? null : columns.read(key);
			Cubes cubes = new Cubes() {
				@Override
				public long[] ys() throws IOException {
					return storedYsAt(key).clone();
				}

				@Override
				public byte[] read(long sectionY) throws IOException {
					DeepPos pos = sectionPos(key, sectionY);
					return removeAfterFlush.contains(pos) ? null : sections.read(pos);
				}
			};
			return assembler.assemble(columnData, cubes);
		} catch (IOException | RuntimeException | DeepWorldStorageError e) {
			throw failed("Could not read " + key + " from '" + root + "'", e);
		}
	}

	/**
	 * Completes once every write submitted before this call is stored and, if
	 * {@code flush} is set, on disk. Fails with a {@link DeepWorldStorageError}
	 * if the flush fails. The outcome of the individual writes is reported by
	 * their own futures, not here. While the storage is being closed and after,
	 * it completes with the closing, which brings everything to disk.
	 */
	public CompletableFuture<Void> synchronise(boolean flush) {
		if (closed) {
			return closedOnDisk.copy(); // close() flushes everything, but may still be at it
		}
		CompletableFuture<?>[] snapshot = pending.values().toArray(new CompletableFuture<?>[0]);
		CompletableFuture<Void> done = new CompletableFuture<>();
		CompletableFuture.allOf(snapshot)
				.handle((ok, error) -> null)
				.thenAcceptAsync(ignored -> {
					if (flush) {
						flushNow();
					}
				}, ioExecutor)
				.whenComplete((ok, error) -> {
					Throwable cause = error instanceof java.util.concurrent.CompletionException ? error.getCause() : error;
					if (cause == null) {
						done.complete(null);
					} else if (cause instanceof RejectedExecutionException && closed) {
						closedOnDisk.whenComplete((closedOk, closeError) -> { // closed meanwhile: close() flushes everything
							if (closeError == null) {
								done.complete(null);
							} else {
								done.completeExceptionally(closeError);
							}
						});
					} else {
						done.completeExceptionally(cause);
					}
				});
		return done;
	}

	/**
	 * Refuses new writes, waits for the writes already submitted, flushes
	 * everything to disk and stops both threads. Blocks the caller; this is the
	 * one place where a caller waits for the disk. Idempotent.
	 *
	 * @throws IOException if the final flush fails
	 */
	@Override
	public void close() throws IOException {
		synchronized (this) {
			if (closed) {
				return;
			}
			closed = true;
		}
		boolean interrupted = false;
		// Every queued supplier finishes first; each hands its store step to the I/O
		// thread before the encode thread ends, so nothing is lost in between.
		encodeExecutor.shutdown();
		while (true) {
			try {
				if (encodeExecutor.awaitTermination(1, TimeUnit.MINUTES)) {
					break;
				}
			} catch (InterruptedException e) {
				interrupted = true;
			}
		}
		Future<Void> finalFlush = ioExecutor.submit(() -> {
			sections.flush();
			if (columns != null) {
				columns.close(); // runs the hook (sections.flush) again: a no-op by now
			}
			removeNoLongerThere();
			sections.close();
			return null;
		});
		ioExecutor.shutdown();
		try {
			while (true) {
				try {
					finalFlush.get();
					closedOnDisk.complete(null);
					break;
				} catch (InterruptedException e) {
					interrupted = true;
				}
			}
		} catch (ExecutionException e) {
			Throwable cause = e.getCause();
			fail(cause);
			String message = "Could not flush DeepWorld storage of '" + root + "' on close: " + cause;
			closedOnDisk.completeExceptionally(new DeepWorldStorageError(message, cause));
			throw new IOException(message, cause);
		} finally {
			if (interrupted) {
				Thread.currentThread().interrupt();
			}
		}
	}
}
