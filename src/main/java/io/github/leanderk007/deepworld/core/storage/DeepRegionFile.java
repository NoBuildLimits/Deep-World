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

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/**
 * A {@code .dwr} region file: up to {@link RegionKey#ENTRIES_PER_REGION} (4096)
 * opaque {@code byte[]} section payloads, addressed by {@link RegionKey#indexOf}.
 * The container moves bytes only; it never interprets a payload.
 *
 * <h2>On-disk layout (all integers big-endian)</h2>
 * <pre>
 * int   magic          0x44575247 ("DWRG")
 * int   formatVersion  {@link #FORMAT_VERSION}
 * int[4096] lengths    payload length per index, -1 = no section
 * bytes payloads       present payloads back to back, in index order
 * </pre>
 *
 * <p>The whole file is held in memory: at most 4096 sections per file. A save
 * writes a temporary sibling file, forces it to the disk and then moves it
 * over the target, so neither a crash nor a power cut mid-write can leave a
 * half-written file under the real name.
 *
 * <p>Not thread-safe; callers must synchronise externally. Plain Java, no
 * Minecraft or loader dependency.
 */
public final class DeepRegionFile {

	/** Format version written to, and required from, the file header. */
	public static final int FORMAT_VERSION = 1;

	/** File header magic: ASCII "DWRG". */
	public static final int MAGIC = 0x44575247;

	private static final int ABSENT = -1;
	private static final int BUFFER = 1 << 16;

	private final byte[][] sections = new byte[RegionKey.ENTRIES_PER_REGION][];
	/** Sum of the lengths of all stored payloads: what this region holds in memory, for cache budgets. */
	private long payloadBytes;

	/** Creates an empty region (no sections). */
	public DeepRegionFile() {
	}

	/**
	 * Reads a region file. A missing file yields an empty region; an existing
	 * but empty (0-byte) file is rejected as corrupt.
	 *
	 * @throws IOException on I/O failure, bad magic, unsupported format version or truncated data
	 */
	public static DeepRegionFile read(Path path) throws IOException {
		try (InputStream in = new BufferedInputStream(Files.newInputStream(path), BUFFER)) {
			return read(in);
		} catch (NoSuchFileException e) {
			return new DeepRegionFile();
		}
	}

	/** Reads a region from a stream; see {@link #read(Path)} for failures. */
	public static DeepRegionFile read(InputStream stream) throws IOException {
		DataInputStream in = new DataInputStream(stream);
		try {
			int magic = in.readInt();
			if (magic != MAGIC) {
				throw new IOException("Not a DeepWorld region file (bad magic 0x" + Integer.toHexString(magic) + ")");
			}
			int version = in.readInt();
			if (version != FORMAT_VERSION) {
				throw new IOException("Unsupported region format version " + version
						+ " (this build reads version " + FORMAT_VERSION + ")");
			}
			int[] lengths = new int[RegionKey.ENTRIES_PER_REGION];
			for (int i = 0; i < lengths.length; i++) {
				lengths[i] = in.readInt();
				if (lengths[i] < ABSENT) {
					throw new IOException("Corrupt region file: negative length at index " + i);
				}
			}
			DeepRegionFile region = new DeepRegionFile();
			for (int i = 0; i < lengths.length; i++) {
				if (lengths[i] != ABSENT) {
					// readNBytes grows as the bytes arrive: a damaged header cannot ask for 2 GB at once.
					byte[] payload = in.readNBytes(lengths[i]);
					if (payload.length != lengths[i]) {
						throw new EOFException();
					}
					region.sections[i] = payload;
					region.payloadBytes += payload.length;
				}
			}
			return region;
		} catch (EOFException e) {
			throw new IOException("Truncated or empty region file", e);
		}
	}

	/**
	 * Writes the region to {@code path} atomically (temp file, forced to disk, then moved, then the folder forced),
	 * creating parent directories.
	 */
	public void write(Path path) throws IOException {
		Path parent = path.toAbsolutePath().getParent();
		Files.createDirectories(parent);
		Path temp = Files.createTempFile(parent, path.getFileName().toString(), ".tmp");
		try {
			try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
				OutputStream out = new BufferedOutputStream(Channels.newOutputStream(channel), BUFFER);
				write(out);
				out.flush();
				// Before the move: otherwise a power cut could leave the new name pointing at unwritten blocks.
				channel.force(true);
			}
			try {
				Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} catch (java.nio.file.AtomicMoveNotSupportedException e) {
				Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
			}
			forceFolder(parent);
		} finally {
			Files.deleteIfExists(temp);
		}
	}

	/**
	 * Forces a folder's entries to disk, so that a move into it survives a power cut before what is written after it
	 * (a column file after its sections). Not every system can open a folder (Windows cannot); there it is left out.
	 */
	public static void forceFolder(Path folder) {
		try (FileChannel channel = FileChannel.open(folder, StandardOpenOption.READ)) {
			channel.force(true);
		} catch (IOException e) {
			// shortcut: no folder sync where the system refuses one; the move itself is still atomic.
		}
	}

	/** Writes the region to a stream. Does not close it. */
	public void write(OutputStream stream) throws IOException {
		DataOutputStream out = new DataOutputStream(stream);
		out.writeInt(MAGIC);
		out.writeInt(FORMAT_VERSION);
		for (byte[] payload : sections) {
			out.writeInt(payload == null ? ABSENT : payload.length);
		}
		for (byte[] payload : sections) {
			if (payload != null) {
				out.write(payload);
			}
		}
		out.flush();
	}

	/** Whether a section is stored at {@code index}. */
	public boolean hasSection(int index) {
		checkIndex(index);
		return sections[index] != null;
	}

	/** A copy of the payload at {@code index}, or {@code null} if none is stored. */
	public byte[] getSection(int index) {
		checkIndex(index);
		byte[] payload = sections[index];
		return payload == null ? null : payload.clone();
	}

	/** Whether exactly {@code payload} is what is stored at {@code index} (false if nothing is stored there). */
	public boolean holds(int index, byte[] payload) {
		checkIndex(index);
		return sections[index] != null && java.util.Arrays.equals(sections[index], payload);
	}

	/** Stores a copy of {@code payload} at {@code index}, replacing any previous one. Empty payloads are allowed. */
	public void putSection(int index, byte[] payload) {
		checkIndex(index);
		if (sections[index] != null) {
			payloadBytes -= sections[index].length;
		}
		sections[index] = payload.clone();
		payloadBytes += payload.length;
	}

	/** Removes the section at {@code index}, if any. */
	public void removeSection(int index) {
		checkIndex(index);
		if (sections[index] != null) {
			payloadBytes -= sections[index].length;
		}
		sections[index] = null;
	}

	/** Total length of all stored payloads in bytes. */
	public long payloadBytes() {
		return payloadBytes;
	}

	/** Number of stored sections. */
	public int sectionCount() {
		int count = 0;
		for (byte[] payload : sections) {
			if (payload != null) {
				count++;
			}
		}
		return count;
	}

	private static void checkIndex(int index) {
		if (index < 0 || index >= RegionKey.ENTRIES_PER_REGION) {
			throw new IndexOutOfBoundsException("Section index " + index + " outside 0.." + (RegionKey.ENTRIES_PER_REGION - 1));
		}
	}
}
