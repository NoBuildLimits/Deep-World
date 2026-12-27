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
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Storage facade: reads and writes 16×16×16 section payloads by {@link DeepPos}.
 * It maps a position to its {@link RegionKey} and in-file index, and keeps the
 * matching {@link DeepRegionFile} open in a cache. Files live at
 * {@code <root>/region3d/r.<rx>.<ry>.<rz>.dwr}. Payloads are opaque bytes.
 *
 * <h2>Caching</h2>
 * A least-recently-used cache holds at most {@link #DEFAULT_MAX_CACHED_REGIONS}
 * regions and at most {@link #DEFAULT_MAX_CACHED_BYTES} bytes of payloads (both
 * configurable); with the default, that many bytes for all storages of the game
 * together ({@link #SHARED_CACHED_BYTES}). A region is loaded from disk on first access only.
 * Writes change the cached region and mark it dirty; nothing reaches the disk
 * until {@link #flush()}, {@link #close()} or the region is evicted from the
 * cache (a dirty region is always saved before it is dropped).
 *
 * <p>The limit that matters is the one in bytes. A region file is read and written
 * as a whole, so a cache smaller than the set of files in use rewrites whole files
 * over and over. One column of regions of a tall world is up to 16 files (4064
 * blocks of height, 256 per file), and with terrain all the way down every one of
 * them holds data: the files around a single player are 64. A count sized for
 * worlds of the game's own height (it was 32) made saving such a world about
 * twenty times slower (DW-045). The count now only bounds the bookkeeping of
 * files that hold next to nothing.
 *
 * <h2>Which sections exist at an X/Z</h2>
 * {@link #cubeYsAt} answers from the region file headers. Which region files there are is listed
 * from the folder once, on first need, and kept up to date with every file this instance creates,
 * so the folder is never listed again.
 *
 * <h2>Locking</h2>
 * All public methods are {@code synchronized} on the instance, so one instance
 * is safe to use from several threads. There is deliberately no operating-system
 * file lock: a world directory must be owned by exactly one {@code SectionStorage}
 * (one per running game or server). Two instances on the same directory would
 * overwrite each other's regions on save. Adding a lock file at world open is a
 * possible later step and would not change this API.
 *
 * <p>Plain Java, no Minecraft or loader dependency.
 */
public final class SectionStorage implements AutoCloseable {

	/** Directory name, under the world root, that holds the region files. */
	public static final String REGION_DIRECTORY = "region3d";

	/** File extension of a region file. */
	public static final String REGION_EXTENSION = ".dwr";

	/** Default cache size in regions; each holds at most 4096 payloads in memory. */
	public static final int DEFAULT_MAX_CACHED_REGIONS = 512;

	/**
	 * Default limit of cached payload bytes: an eighth of the largest heap the JVM may use, but
	 * at least 64 MiB and at most 512 MiB.
	 */
	public static final long DEFAULT_MAX_CACHED_BYTES =
			Math.max(64L << 20, Math.min(512L << 20, Runtime.getRuntime().maxMemory() / 8));

	/**
	 * Payload bytes cached by every storage opened with the default budget, section and column storages of every kind
	 * and dimension together: the default budget is the whole game's, not each one's (nine storages of an eighth of the
	 * heap each would not fit 1 GB). Each storage evicts its own files while the total is over it.
	 */
	static final java.util.concurrent.atomic.AtomicLong SHARED_CACHED_BYTES = new java.util.concurrent.atomic.AtomicLong();

	private final Path regionDirectory;
	private final int maxCachedRegions;
	private final long maxCachedBytes;
	/** {@link #SHARED_CACHED_BYTES} for a storage with the default budget, else null. */
	private final java.util.concurrent.atomic.AtomicLong shared;
	/** Sum of {@link DeepRegionFile#payloadBytes()} over the cache. */
	private long cachedBytes;
	private final LinkedHashMap<RegionKey, DeepRegionFile> cache = new LinkedHashMap<>(16, 0.75f, true);
	/** Per dirty region: the in-file indices changed since the region was last written out. */
	private final Map<RegionKey, BitSet> dirty = new HashMap<>();
	/** Per region column (rx, rz): the region Ys that have a file or got a section from this instance; built on first need. */
	private Map<RegionColumn, java.util.TreeSet<Long>> regionYs;
	private int regionLoads;
	private long changedWrites;
	private long unchangedWrites;

	/** Opens storage for the world at {@code worldRoot}, with the default cache size. */
	public SectionStorage(Path worldRoot) {
		this(worldRoot, DEFAULT_MAX_CACHED_REGIONS);
	}

	/** Opens storage for the world at {@code worldRoot}, caching up to {@code maxCachedRegions} (at least 1). */
	public SectionStorage(Path worldRoot, int maxCachedRegions) {
		this(worldRoot, REGION_DIRECTORY, maxCachedRegions);
	}

	/**
	 * Opens storage in the folder {@code directory} under {@code worldRoot}: {@value #REGION_DIRECTORY}
	 * for block states, or another section-addressed folder of {@link StoredData}.
	 */
	public SectionStorage(Path worldRoot, String directory, int maxCachedRegions) {
		this(worldRoot, directory, maxCachedRegions, DEFAULT_MAX_CACHED_BYTES, SHARED_CACHED_BYTES);
	}

	/**
	 * @param maxCachedRegions cache size in files (at least 1)
	 * @param maxCachedBytes   cache size in payload bytes (at least 1); the region in use is kept
	 *                         even if it alone is larger
	 */
	public SectionStorage(Path worldRoot, String directory, int maxCachedRegions, long maxCachedBytes) {
		this(worldRoot, directory, maxCachedRegions, maxCachedBytes, null);
	}

	private SectionStorage(Path worldRoot, String directory, int maxCachedRegions, long maxCachedBytes,
			java.util.concurrent.atomic.AtomicLong shared) {
		if (maxCachedRegions < 1) {
			throw new IllegalArgumentException("maxCachedRegions must be at least 1");
		}
		if (maxCachedBytes < 1) {
			throw new IllegalArgumentException("maxCachedBytes must be at least 1");
		}
		this.maxCachedBytes = maxCachedBytes;
		this.shared = shared;
		this.regionDirectory = worldRoot.resolve(directory);
		this.maxCachedRegions = maxCachedRegions;
	}

	/** The path of the region file for {@code key}. */
	public Path pathOf(RegionKey key) {
		return regionDirectory.resolve(key + REGION_EXTENSION);
	}

	/** A copy of the payload of the section containing {@code pos}, or {@code null} if none is stored. */
	public synchronized byte[] read(DeepPos pos) throws IOException {
		return region(RegionKey.of(pos)).getSection(RegionKey.indexOf(pos));
	}

	/** Whether a section is stored for {@code pos}: whether that cube exists (its slot in the region file header). */
	public synchronized boolean has(DeepPos pos) throws IOException {
		return region(RegionKey.of(pos)).hasSection(RegionKey.indexOf(pos));
	}

	/**
	 * Stores a copy of {@code payload} for the section containing {@code pos}. Held in memory until flushed.
	 *
	 * <p>A payload equal to the one already stored changes nothing: the region is not marked dirty,
	 * its file is not written again. The game saves a chunk as a whole column when a single block in
	 * it changed; with this the files that reach the disk are those of the sections that did change.
	 * The section, not the column, is the unit that is saved.
	 */
	public synchronized void write(DeepPos pos, byte[] payload) throws IOException {
		RegionKey key = RegionKey.of(pos);
		int index = RegionKey.indexOf(pos);
		DeepRegionFile region = region(key);
		if (region.holds(index, payload)) {
			unchangedWrites++;
			return;
		}
		changedWrites++;
		regionYs().computeIfAbsent(new RegionColumn(key.rx(), key.rz()), k -> new java.util.TreeSet<>()).add(key.ry());
		long before = region.payloadBytes();
		region.putSection(index, payload);
		addCached(region.payloadBytes() - before);
		dirty.computeIfAbsent(key, k -> new BitSet()).set(index);
		evictIfNeeded(key); // the region may have grown past the budget
	}

	/** Removes the section containing {@code pos}, if any. Held in memory until flushed. */
	public synchronized void remove(DeepPos pos) throws IOException {
		RegionKey key = RegionKey.of(pos);
		int index = RegionKey.indexOf(pos);
		DeepRegionFile region = region(key);
		long before = region.payloadBytes();
		region.removeSection(index);
		addCached(region.payloadBytes() - before);
		dirty.computeIfAbsent(key, k -> new BitSet()).set(index);
	}

	/**
	 * The section Ys, ascending, of the sections stored at section X {@code sectionX} and section Z
	 * {@code sectionZ}: those whose slot in their region file header is present, written but not yet
	 * flushed ones included. Reads every region file of that region column that exists.
	 */
	public synchronized long[] cubeYsAt(long sectionX, long sectionZ) throws IOException {
		int axis = RegionKey.SECTIONS_PER_REGION_AXIS;
		long rx = Math.floorDiv(sectionX, axis);
		long rz = Math.floorDiv(sectionZ, axis);
		java.util.TreeSet<Long> ys = regionYs().get(new RegionColumn(rx, rz));
		if (ys == null) {
			return new long[0];
		}
		int localX = (int) Math.floorMod(sectionX, (long) axis);
		int localZ = (int) Math.floorMod(sectionZ, (long) axis);
		long[] found = new long[ys.size() * axis];
		int n = 0;
		for (long ry : ys) {
			DeepRegionFile region = region(new RegionKey(rx, ry, rz));
			for (int localY = 0; localY < axis; localY++) {
				// RegionKey#indexOf without a DeepPos: X most significant, Z least.
				if (region.hasSection((localX * axis + localY) * axis + localZ)) {
					found[n++] = ry * axis + localY;
				}
			}
		}
		return java.util.Arrays.copyOf(found, n);
	}

	/** Saves every dirty cached region to disk. */
	public synchronized void flush() throws IOException {
		for (Map.Entry<RegionKey, DeepRegionFile> entry : cache.entrySet()) {
			save(entry.getKey(), entry.getValue());
		}
	}

	/** Saves all dirty regions and empties the cache. */
	@Override
	public synchronized void close() throws IOException {
		flush();
		cache.clear();
		addCached(-cachedBytes);
	}

	/** How many times a region file has been read from disk (for tests and diagnostics). */
	public synchronized int regionLoads() {
		return regionLoads;
	}

	/** How many {@link #write} calls stored a payload that differed from what was there. */
	public synchronized long changedWrites() {
		return changedWrites;
	}

	/** How many {@link #write} calls found their payload already stored and changed nothing. */
	public synchronized long unchangedWrites() {
		return unchangedWrites;
	}

	/** Number of regions currently cached. */
	public synchronized int cachedRegions() {
		return cache.size();
	}

	/** Payload bytes currently cached. */
	public synchronized long cachedBytes() {
		return cachedBytes;
	}

	/** The region Ys per region column, listed from the folder on first call. */
	private Map<RegionColumn, java.util.TreeSet<Long>> regionYs() throws IOException {
		if (regionYs == null) {
			Map<RegionColumn, java.util.TreeSet<Long>> listed = new HashMap<>();
			if (Files.isDirectory(regionDirectory)) {
				try (DirectoryStream<Path> files = Files.newDirectoryStream(regionDirectory, "r.*" + REGION_EXTENSION)) {
					for (Path file : files) {
						RegionKey key = parseFileName(file.getFileName().toString());
						if (key != null) {
							listed.computeIfAbsent(new RegionColumn(key.rx(), key.rz()), k -> new java.util.TreeSet<>()).add(key.ry());
						}
					}
				}
			}
			regionYs = listed;
		}
		return regionYs;
	}

	/** The key of a region file named {@code r.<rx>.<ry>.<rz>.dwr} exactly as {@link #pathOf} names it, else {@code null}. */
	static RegionKey parseFileName(String name) {
		if (!name.endsWith(REGION_EXTENSION)) {
			return null;
		}
		String[] parts = name.substring(0, name.length() - REGION_EXTENSION.length()).split("\\.", -1);
		if (parts.length != 4 || !parts[0].equals("r")) {
			return null;
		}
		try {
			RegionKey key = new RegionKey(Long.parseLong(parts[1]), Long.parseLong(parts[2]), Long.parseLong(parts[3]));
			return (key + REGION_EXTENSION).equals(name) ? key : null;
		} catch (NumberFormatException e) {
			return null;
		}
	}

	/** A column of region files: every region Y at one region X and Z. */
	private record RegionColumn(long rx, long rz) {
	}

	private DeepRegionFile region(RegionKey key) throws IOException {
		DeepRegionFile region = cache.get(key);
		if (region != null) {
			return region;
		}
		region = DeepRegionFile.read(pathOf(key));
		regionLoads++;
		cache.put(key, region);
		addCached(region.payloadBytes());
		evictIfNeeded(key);
		return region;
	}

	/** Drops least-recently-used regions beyond either limit, saving dirty ones first. {@code keep} is never evicted. */
	private void evictIfNeeded(RegionKey keep) throws IOException {
		if (!overLimit()) {
			return;
		}
		Iterator<Map.Entry<RegionKey, DeepRegionFile>> it = cache.entrySet().iterator();
		while (overLimit() && it.hasNext()) {
			Map.Entry<RegionKey, DeepRegionFile> eldest = it.next();
			if (eldest.getKey().equals(keep)) {
				continue;
			}
			save(eldest.getKey(), eldest.getValue());
			addCached(-eldest.getValue().payloadBytes());
			it.remove();
		}
	}

	private boolean overLimit() {
		return cache.size() > maxCachedRegions || cachedBytes > maxCachedBytes || shared != null && shared.get() > maxCachedBytes;
	}

	private void addCached(long bytes) {
		cachedBytes += bytes;
		if (shared != null) {
			shared.addAndGet(bytes);
		}
	}

	private void save(RegionKey key, DeepRegionFile region) throws IOException {
		BitSet changed = dirty.get(key);
		if (changed != null) {
			region.write(pathOf(key));
			dirty.remove(key);
		}
	}
}
