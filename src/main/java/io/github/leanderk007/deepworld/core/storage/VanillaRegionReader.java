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
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads a vanilla region file ({@code r.<x>.<z>.mca}, 32×32 chunks) for the one-time vanilla import
 * (everything-cubic step 25, Q0), strictly read-only: the file is opened for reading only and never
 * written, padded or locked, so the vanilla world stays exactly as it was. Vanilla's own
 * {@code RegionFile} opens its files for writing and pads them on close, which is why it is not used.
 *
 * <p>Hands out each chunk's stream as stored (its compression id and the compressed bytes, from the
 * file or from its {@code c.<x>.<z>.mcc} file for an oversized chunk); decompressing and reading the
 * NBT is the caller's. A slot vanilla would not read (bad sector, truncated or missing stream) is a
 * {@link DamagedChunkException}, which vanilla's reader treats as "no chunk"; any other I/O failure
 * is a plain {@link IOException}.
 *
 * <p>Plain Java, no Minecraft or loader dependency. Not thread-safe; one thread at a time.
 */
public final class VanillaRegionReader implements AutoCloseable {

	/** Chunks per region side. */
	public static final int CHUNKS_PER_SIDE = 32;
	/** Slots in a region file, one per chunk. */
	public static final int SLOTS = CHUNKS_PER_SIDE * CHUNKS_PER_SIDE;

	private static final int SECTOR_BYTES = 4096;
	private static final int HEADER_BYTES = 2 * SECTOR_BYTES;
	private static final int EXTERNAL_FLAG = 0x80;
	private static final Pattern REGION_NAME = Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mca");

	/** A region file's position, in regions. */
	public record RegionPos(int x, int z) {
	}

	/**
	 * One chunk's stream as stored.
	 *
	 * @param compression vanilla's compression id, without the external-file flag
	 * @param stream      the compressed bytes
	 */
	public record Payload(long chunkX, long chunkZ, int compression, byte[] stream) {
	}

	/** A slot that holds no readable chunk; vanilla's reader logs it and reads no chunk. */
	public static final class DamagedChunkException extends IOException {
		private static final long serialVersionUID = 1L;

		public DamagedChunkException(String message) {
			super(message);
		}
	}

	private final Path file;
	private final RegionPos pos;
	private final FileChannel channel;
	private final int[] offsets = new int[SLOTS];
	private final long size;

	private VanillaRegionReader(Path file, RegionPos pos) throws IOException {
		this.file = file;
		this.pos = pos;
		this.channel = FileChannel.open(file, StandardOpenOption.READ);
		try {
			this.size = channel.size();
			ByteBuffer header = ByteBuffer.allocate(HEADER_BYTES);
			while (header.hasRemaining() && channel.read(header, header.position()) > 0) {
				// read on: a short header leaves the rest zero, as vanilla does ("truncated header")
			}
			header.flip();
			for (int i = 0; i < SLOTS && header.remaining() >= Integer.BYTES; i++) {
				offsets[i] = header.getInt();
			}
		} catch (IOException | RuntimeException e) {
			channel.close();
			throw e;
		}
	}

	/** The position of a region file named {@code r.<x>.<z>.mca}; empty for any other name. */
	public static Optional<RegionPos> regionOf(String fileName) {
		Matcher m = REGION_NAME.matcher(fileName);
		if (!m.matches()) {
			return Optional.empty();
		}
		try {
			return Optional.of(new RegionPos(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))));
		} catch (NumberFormatException e) {
			return Optional.empty();
		}
	}

	/**
	 * Opens {@code file} for reading.
	 *
	 * @throws IllegalArgumentException if its name is not a region file's ({@link #regionOf})
	 */
	public static VanillaRegionReader open(Path file) throws IOException {
		RegionPos pos = regionOf(String.valueOf(file.getFileName()))
				.orElseThrow(() -> new IllegalArgumentException("not a vanilla region file name: " + file.getFileName()));
		return new VanillaRegionReader(file, pos);
	}

	public RegionPos pos() {
		return pos;
	}

	/** Whether slot {@code slot} ({@code localX + localZ * 32}) is in use. */
	public boolean hasChunk(int slot) {
		return offsets[slot] != 0;
	}

	/**
	 * The stored stream of slot {@code slot} ({@code localX + localZ * 32}); {@code null} if the slot is not in use.
	 *
	 * @throws DamagedChunkException if the slot is in use but holds no readable stream
	 */
	public Payload read(int slot) throws IOException {
		int offset = offsets[slot];
		if (offset == 0) {
			return null;
		}
		long chunkX = (long) pos.x() * CHUNKS_PER_SIDE + (slot % CHUNKS_PER_SIDE);
		long chunkZ = (long) pos.z() * CHUNKS_PER_SIDE + (slot / CHUNKS_PER_SIDE);
		String where = "chunk " + chunkX + ", " + chunkZ + " in " + file.getFileName();
		long sector = (offset >>> 8) & 0xFFFFFFL;
		int sectors = offset & 0xFF;
		if (sector < 2) {
			throw new DamagedChunkException(where + " overlaps the header (sector " + sector + ")");
		}
		if (sectors == 0) {
			throw new DamagedChunkException(where + " has a size of 0 sectors");
		}
		if (sector * SECTOR_BYTES > size) {
			throw new DamagedChunkException(where + " lies past the end of the file (sector " + sector + ")");
		}
		ByteBuffer buffer = ByteBuffer.allocate(sectors * SECTOR_BYTES);
		long at = sector * SECTOR_BYTES;
		while (buffer.hasRemaining()) {
			int n = channel.read(buffer, at + buffer.position());
			if (n <= 0) {
				break;
			}
		}
		buffer.flip();
		if (buffer.remaining() < 5) {
			throw new DamagedChunkException(where + " has a truncated header");
		}
		int length = buffer.getInt();
		int compression = buffer.get() & 0xFF;
		if (length == 0) {
			throw new DamagedChunkException(where + " is allocated, but its stream is missing");
		}
		if ((compression & EXTERNAL_FLAG) != 0) {
			Path external = file.resolveSibling("c." + chunkX + "." + chunkZ + ".mcc");
			if (!Files.isRegularFile(external)) {
				throw new DamagedChunkException(where + " is stored in " + external.getFileName() + ", which is not a file");
			}
			return new Payload(chunkX, chunkZ, compression & ~EXTERNAL_FLAG, Files.readAllBytes(external));
		}
		int streamLength = length - 1;
		if (streamLength < 0) {
			throw new DamagedChunkException(where + " declares a negative size");
		}
		if (streamLength > buffer.remaining()) {
			throw new DamagedChunkException(where + " has a truncated stream");
		}
		byte[] stream = new byte[streamLength];
		buffer.get(stream);
		return new Payload(chunkX, chunkZ, compression, stream);
	}

	@Override
	public void close() throws IOException {
		channel.close();
	}
}
