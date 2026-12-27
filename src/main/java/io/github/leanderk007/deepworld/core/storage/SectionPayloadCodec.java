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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Encodes the block states of one 16×16×16 section as a palette plus a
 * bit-packed index array. Loader-independent: block states are opaque strings
 * (the caller decides how a state is serialised), so no Minecraft classes are
 * needed here.
 *
 * <p>Cell order is {@code (y * 16 + z) * 16 + x}, as in vanilla. Layout
 * (big-endian):
 * <pre>
 * byte  formatVersion   currently 1
 * short paletteSize     1..4096
 * UTF   palette entries paletteSize times
 * byte  bitsPerEntry    ceil(log2(paletteSize)); 0 means the section is uniform
 * long[] packed         only if bitsPerEntry &gt; 0; entries never span two longs
 * </pre>
 *
 * <p>Stateless and thread-safe.
 */
public final class SectionPayloadCodec {

	public static final int FORMAT_VERSION = 1;
	/** Number of block cells in one section. */
	public static final int CELLS = 16 * 16 * 16;

	private SectionPayloadCodec() {
	}

	/** Encodes {@code states} (length {@link #CELLS}, no nulls) into a payload. */
	public static byte[] encode(String[] states) {
		if (states.length != CELLS) {
			throw new IllegalArgumentException("Expected " + CELLS + " states, got " + states.length);
		}
		Map<String, Integer> ids = new HashMap<>();
		List<String> palette = new ArrayList<>();
		int[] indices = new int[CELLS];
		for (int i = 0; i < CELLS; i++) {
			String state = states[i];
			if (state == null) {
				throw new IllegalArgumentException("Null state at cell " + i);
			}
			Integer id = ids.get(state);
			if (id == null) {
				id = palette.size();
				ids.put(state, id);
				palette.add(state);
			}
			indices[i] = id;
		}
		return write(palette, indices);
	}

	/**
	 * Encodes a section given as a palette and one palette index per cell: the same payload, byte
	 * for byte, as {@link #encode(String[])} gives for {@code states[i] = palette[cells[i]]}, without
	 * building those 4096 strings. Palette entries no cell uses are left out and equal entries are
	 * merged, so the payload does not depend on how the caller's palette happened to be arranged.
	 *
	 * @param palette the states, no nulls; may hold unused or repeated entries
	 * @param cells   length {@link #CELLS}; each an index into {@code palette}
	 */
	public static byte[] encode(String[] palette, int[] cells) {
		if (cells.length != CELLS) {
			throw new IllegalArgumentException("Expected " + CELLS + " cells, got " + cells.length);
		}
		// Equal strings count as one state, whichever palette index a cell names it by.
		int[] canonical = new int[palette.length];
		Map<String, Integer> firstIndex = new HashMap<>();
		for (int i = 0; i < palette.length; i++) {
			if (palette[i] == null) {
				throw new IllegalArgumentException("Null state in the palette at " + i);
			}
			Integer first = firstIndex.putIfAbsent(palette[i], i);
			canonical[i] = first == null ? i : first;
		}
		int[] newId = new int[palette.length];
		java.util.Arrays.fill(newId, -1);
		List<String> used = new ArrayList<>();
		int[] indices = new int[CELLS];
		for (int i = 0; i < CELLS; i++) {
			int cell = cells[i];
			if (cell < 0 || cell >= palette.length) {
				throw new IllegalArgumentException("Palette index " + cell + " out of range at cell " + i);
			}
			int state = canonical[cell];
			int id = newId[state];
			if (id < 0) {
				id = used.size(); // order of first appearance, as in encode(String[])
				newId[state] = id;
				used.add(palette[state]);
			}
			indices[i] = id;
		}
		return write(used, indices);
	}

	private static byte[] write(List<String> palette, int[] indices) {
		int bits = bitsFor(palette.size());
		try {
			// Sized for what follows, so that the buffer is not grown and copied a dozen times per section:
			// the packed cells, and a guess at the palette's names that is right for all but long property lists.
			int packedBytes = bits == 0 ? 0 : (CELLS + 64 / bits - 1) / (64 / bits) * Long.BYTES;
			ByteArrayOutputStream bytes = new ByteArrayOutputStream(16 + palette.size() * 48 + packedBytes);
			DataOutputStream out = new DataOutputStream(bytes);
			out.writeByte(FORMAT_VERSION);
			out.writeShort(palette.size());
			for (String entry : palette) {
				out.writeUTF(entry);
			}
			out.writeByte(bits);
			if (bits > 0) {
				// Word by word: a division and a remainder per cell made this loop the most expensive
				// part of saving a chunk once every section of a column held rock (DW-045).
				int cell = 0;
				while (cell < CELLS) {
					long word = 0;
					for (int shift = 0; shift <= 64 - bits && cell < CELLS; shift += bits) {
						word |= (long) indices[cell++] << shift;
					}
					out.writeLong(word);
				}
			}
			out.flush();
			return bytes.toByteArray();
		} catch (IOException e) {
			throw new IllegalStateException("In-memory write failed", e); // cannot happen
		}
	}

	/** A decoded payload as it is stored: the palette and one palette index per cell. */
	public record Cells(String[] palette, int[] cells) {
	}

	/**
	 * Decodes a payload written by {@link #encode}. Throws on an unknown version
	 * or any malformed or truncated data rather than guessing.
	 */
	public static String[] decode(byte[] payload) throws IOException {
		Cells decoded = decodeCells(payload);
		String[] states = new String[CELLS];
		for (int i = 0; i < CELLS; i++) {
			states[i] = decoded.palette()[decoded.cells()[i]];
		}
		return states;
	}

	/**
	 * Decodes a payload into its palette and one palette index per cell, with the same strictness
	 * as {@link #decode}: for callers that would only turn the 4096 strings back into indices.
	 */
	public static Cells decodeCells(byte[] payload) throws IOException {
		DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload));
		int version = in.readUnsignedByte();
		if (version != FORMAT_VERSION) {
			throw new IOException("Unsupported section payload version " + version);
		}
		int size = in.readUnsignedShort();
		if (size < 1 || size > CELLS) {
			throw new IOException("Bad palette size " + size);
		}
		String[] palette = new String[size];
		for (int i = 0; i < size; i++) {
			palette[i] = in.readUTF();
		}
		int bits = in.readUnsignedByte();
		if (bits != bitsFor(size)) {
			throw new IOException("Bits per entry " + bits + " does not match palette size " + size);
		}
		int[] cells = new int[CELLS];
		if (bits > 0) {
			int perLong = 64 / bits;
			long mask = (1L << bits) - 1;
			int words = (CELLS + perLong - 1) / perLong;
			int cell = 0;
			for (int w = 0; w < words; w++) {
				long word = in.readLong();
				for (int k = 0; k < perLong && cell < CELLS; k++) {
					int index = (int) (word & mask);
					word >>>= bits;
					if (index >= size) {
						throw new IOException("Palette index " + index + " out of range at cell " + cell);
					}
					cells[cell++] = index;
				}
			}
		}
		if (in.available() != 0) {
			throw new IOException("Trailing bytes in section payload");
		}
		return new Cells(palette, cells);
	}

	private static int bitsFor(int paletteSize) {
		return paletteSize <= 1 ? 0 : 32 - Integer.numberOfLeadingZeros(paletteSize - 1);
	}
}
