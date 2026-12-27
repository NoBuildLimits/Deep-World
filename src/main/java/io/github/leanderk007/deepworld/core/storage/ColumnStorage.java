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

import java.io.IOException;
import java.nio.file.Path;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The 2D store: per-X/Z payloads, kept opaque. Mirrors {@link SectionStorage}:
 * files live at {@code <root>/columns/c.<cx>.<cz>.dwr}, 64×64 X/Zs each, in the
 * same container format as section files ({@link DeepRegionFile}), reused
 * unchanged.
 *
 * <h2>2D data only (storage format 7, Q3)</h2>
 * For chunks a payload here is a {@link ColumnDataCodec} payload: job status,
 * surface index, structure starts and references. Nothing of any cube is
 * stored here, and whether a cube exists is never read from here: a cube
 * exists exactly when {@link SectionStorage#has} finds its slot in the
 * {@code region3d/} header.
 *
 * <p>Caching and locking behave exactly as in {@link SectionStorage}: a
 * write-back LRU cache of whole files, dirty files saved on {@link #flush()},
 * {@link #close()} or eviction, and every public method {@code synchronized}.
 * A missing file reads as empty; a corrupt file (bad magic, unsupported version,
 * truncated) throws {@link IOException}. A directory must have exactly one owner.
 *
 * <h2>Commit order</h2>
 * An optional {@link BeforeWriteOut} hook runs before any column file is written
 * out, on every path that writes one (flush, close, eviction). DeepWorld uses it
 * to flush the section files first, so a column on disk always implies that its
 * sections are on disk. If the hook throws, no column file is written and the
 * files stay dirty and cached, so nothing is lost.
 *
 * <p>Plain Java, no Minecraft or loader dependency.
 */
public final class ColumnStorage implements AutoCloseable {

	/** Directory name, under the world root, that holds the column files. */
	public static final String COLUMN_DIRECTORY = "columns";

	/** File extension of a column file. */
	public static final String COLUMN_EXTENSION = SectionStorage.REGION_EXTENSION;

	/** Default cache size in column files. */
	public static final int DEFAULT_MAX_CACHED_REGIONS = 32;

	/**
	 * Cached payload bytes of one column storage: half the game's default budget. Generous, since evicting a dirty
	 * column file first flushes its sections ({@link BeforeWriteOut}); the bytes also count in the game's total, so the
	 * section caches make room for them.
	 */
	public static final long MAX_CACHED_BYTES = SectionStorage.DEFAULT_MAX_CACHED_BYTES / 2;

	private final Path columnDirectory;
	private final int maxCachedRegions;
	/** Sum of {@link DeepRegionFile#payloadBytes()} over the cache; also counted in {@link SectionStorage#SHARED_CACHED_BYTES}. */
	private long cachedBytes;
	private final LinkedHashMap<ColumnKey.Region, DeepRegionFile> cache = new LinkedHashMap<>(16, 0.75f, true);
	/** Per dirty file: the in-file indices changed since the file was last written out. */
	private final Map<ColumnKey.Region, BitSet> dirty = new HashMap<>();
	private int regionLoads;
	private BeforeWriteOut beforeWriteOut;

	/** Runs before column files are written out; see the class comment. */
	@FunctionalInterface
	public interface BeforeWriteOut {
		void run() throws IOException;
	}

	/** Opens column storage for the world at {@code worldRoot}, with the default cache size. */
	public ColumnStorage(Path worldRoot) {
		this(worldRoot, DEFAULT_MAX_CACHED_REGIONS);
	}

	/** Opens column storage for the world at {@code worldRoot}, caching up to {@code maxCachedRegions} (at least 1). */
	public ColumnStorage(Path worldRoot, int maxCachedRegions) {
		this(worldRoot, COLUMN_DIRECTORY, maxCachedRegions);
	}

	/**
	 * Opens column storage in the folder {@code directory} under {@code worldRoot}:
	 * {@value #COLUMN_DIRECTORY} for chunks, or another column-addressed folder of {@link StoredData}.
	 */
	public ColumnStorage(Path worldRoot, String directory, int maxCachedRegions) {
		if (maxCachedRegions < 1) {
			throw new IllegalArgumentException("maxCachedRegions must be at least 1");
		}
		this.columnDirectory = worldRoot.resolve(directory);
		this.maxCachedRegions = maxCachedRegions;
	}

	/** Sets (or, with {@code null}, clears) the hook that runs before column files are written out. */
	public synchronized void setBeforeWriteOut(BeforeWriteOut hook) {
		this.beforeWriteOut = hook;
	}

	/** The path of the column file for {@code region}. */
	public Path pathOf(ColumnKey.Region region) {
		return columnDirectory.resolve(region + COLUMN_EXTENSION);
	}

	/** A copy of the payload of {@code key}, or {@code null} if none is stored. */
	public synchronized byte[] read(ColumnKey key) throws IOException {
		return region(key.region()).getSection(key.index());
	}

	/** Whether a payload is stored for {@code key}. */
	public synchronized boolean has(ColumnKey key) throws IOException {
		return region(key.region()).hasSection(key.index());
	}

	/** Stores a copy of {@code payload} for {@code key}. Held in memory until flushed. */
	public synchronized void write(ColumnKey key, byte[] payload) throws IOException {
		ColumnKey.Region region = key.region();
		DeepRegionFile file = region(region);
		if (file.holds(key.index(), payload)) {
			return; // exactly what is stored: nothing to write again (see SectionStorage#write)
		}
		long before = file.payloadBytes();
		file.putSection(key.index(), payload);
		addCached(file.payloadBytes() - before);
		dirty.computeIfAbsent(region, k -> new BitSet()).set(key.index());
		evictIfNeeded(region); // the file may have grown past the budget
	}

	/** Removes the payload of {@code key}, if any. Held in memory until flushed. */
	public synchronized void remove(ColumnKey key) throws IOException {
		ColumnKey.Region region = key.region();
		DeepRegionFile file = region(region);
		long before = file.payloadBytes();
		file.removeSection(key.index());
		addCached(file.payloadBytes() - before);
		dirty.computeIfAbsent(region, k -> new BitSet()).set(key.index());
	}

	/** Saves every dirty cached file to disk. */
	public synchronized void flush() throws IOException {
		if (dirty.isEmpty()) {
			return;
		}
		runBeforeWriteOut(); // once per flush; if it throws, nothing is written and all stays dirty
		for (Map.Entry<ColumnKey.Region, DeepRegionFile> entry : cache.entrySet()) {
			save(entry.getKey(), entry.getValue());
		}
	}

	/** Saves all dirty files and empties the cache. */
	@Override
	public synchronized void close() throws IOException {
		flush();
		cache.clear();
		addCached(-cachedBytes);
	}

	/** How many times a column file has been read from disk (for tests and diagnostics). */
	public synchronized int regionLoads() {
		return regionLoads;
	}

	/** Number of column files currently cached. */
	public synchronized int cachedRegions() {
		return cache.size();
	}

	private DeepRegionFile region(ColumnKey.Region key) throws IOException {
		DeepRegionFile file = cache.get(key);
		if (file != null) {
			return file;
		}
		file = DeepRegionFile.read(pathOf(key));
		regionLoads++;
		cache.put(key, file);
		addCached(file.payloadBytes());
		evictIfNeeded(key);
		return file;
	}

	/** Drops least-recently-used files beyond the count or {@link #MAX_CACHED_BYTES}, saving dirty ones first. {@code keep} is never evicted. */
	private void evictIfNeeded(ColumnKey.Region keep) throws IOException {
		Iterator<Map.Entry<ColumnKey.Region, DeepRegionFile>> it = cache.entrySet().iterator();
		while ((cache.size() > maxCachedRegions || cachedBytes > MAX_CACHED_BYTES) && it.hasNext()) {
			Map.Entry<ColumnKey.Region, DeepRegionFile> eldest = it.next();
			if (eldest.getKey().equals(keep)) {
				continue;
			}
			if (dirty.containsKey(eldest.getKey())) {
				runBeforeWriteOut(); // if it throws, the file stays cached and dirty
			}
			save(eldest.getKey(), eldest.getValue());
			addCached(-eldest.getValue().payloadBytes());
			it.remove();
		}
	}

	private void addCached(long bytes) {
		cachedBytes += bytes;
		SectionStorage.SHARED_CACHED_BYTES.addAndGet(bytes);
	}

	private void runBeforeWriteOut() throws IOException {
		if (beforeWriteOut != null) {
			beforeWriteOut.run();
		}
	}

	private void save(ColumnKey.Region key, DeepRegionFile file) throws IOException {
		BitSet changed = dirty.get(key);
		if (changed != null) {
			file.write(pathOf(key));
			dirty.remove(key);
		}
	}
}
