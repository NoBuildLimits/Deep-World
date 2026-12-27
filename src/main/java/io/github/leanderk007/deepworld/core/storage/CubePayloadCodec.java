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
import java.io.EOFException;
import java.io.IOException;
import java.util.Arrays;

/**
 * One cube's payload in storage format 7: everything stored about a 16×16×16
 * section, and nothing about any other. Three opaque parts and a flag.
 *
 * <ul>
 *   <li><b>Blocks</b>: the block states, a {@link SectionPayloadCodec}
 *       payload, or absent if the cube stores none (all air).
 *   <li><b>Rest</b>: biomes, light, block entities, scheduled ticks and
 *       post-processing marks, opaque here (the vanilla layer writes them as
 *       gzip NBT in vanilla's own forms), or absent if the cube has none.
 *   <li><b>Surface</b>: the cube's contribution to its X/Z's surface index
 *       (Q4), opaque here (the surface tracker's per-cube form), or absent if
 *       the cube contributes nothing.
 *   <li><b>Generated</b>: whether generation is finished for this cube, so a
 *       stored cube need not be generated again.
 * </ul>
 *
 * <p>Whether a cube exists is not said here: a cube exists exactly when its
 * slot in the {@link DeepRegionFile} header of {@code region3d/} is present
 * (Q3). So an existing cube may have every part absent (an empty cube).
 *
 * <p>Layout, big-endian: {@code byte} version {@value #VERSION}, {@code byte}
 * flags (bit 0 = generated, all other bits zero), then for blocks, rest and
 * surface in that order an {@code int} length ({@code -1} = absent) and the
 * bytes. Version 1 is {@link SectionPayloadCodec}'s own first byte (storage
 * format 4) and version 2 the cube payload of storage format 5/6; neither is
 * read. Strict decode: another version, unknown flag bits, a length below −1,
 * truncation or trailing bytes is an {@code IOException}.
 *
 * <p>SAVE: storage format 7. Plain Java, stateless, thread-safe.
 */
public final class CubePayloadCodec {

	/** Version byte of a cube payload. SAVE: storage format 7. */
	public static final int VERSION = 3;

	/** Flag bit: generation is finished for the cube. */
	static final int FLAG_GENERATED = 1;

	private static final int ABSENT = -1;

	private CubePayloadCodec() {
	}

	/**
	 * The parts of a cube payload; any of them may be {@code null} (absent).
	 *
	 * @param blocks    a {@link SectionPayloadCodec} payload, or {@code null}
	 * @param rest      the vanilla layer's encoding of the cube's other data, or {@code null}
	 * @param surface   the cube's surface contribution, or {@code null}
	 * @param generated whether generation is finished for the cube
	 */
	public record Parts(byte[] blocks, byte[] rest, byte[] surface, boolean generated) {

		@Override
		public boolean equals(Object other) {
			return other instanceof Parts(byte[] otherBlocks, byte[] otherRest, byte[] otherSurface, boolean otherGenerated)
					&& Arrays.equals(blocks, otherBlocks) && Arrays.equals(rest, otherRest)
					&& Arrays.equals(surface, otherSurface) && generated == otherGenerated;
		}

		@Override
		public int hashCode() {
			return ((31 * Arrays.hashCode(blocks) + Arrays.hashCode(rest)) * 31 + Arrays.hashCode(surface)) * 31
					+ Boolean.hashCode(generated);
		}

		@Override
		public String toString() {
			return "Parts[blocks " + describe(blocks) + ", rest " + describe(rest) + ", surface " + describe(surface)
					+ (generated ? ", generated" : ", not generated") + "]";
		}

		private static String describe(byte[] part) {
			return part == null ? "absent" : part.length + " bytes";
		}
	}

	/** The payload holding {@code parts}. */
	public static byte[] encode(Parts parts) {
		int size = 2 + 12 + length(parts.blocks()) + length(parts.rest()) + length(parts.surface());
		ByteArrayOutputStream bytes = new ByteArrayOutputStream(size);
		try (DataOutputStream out = new DataOutputStream(bytes)) {
			out.writeByte(VERSION);
			out.writeByte(parts.generated() ? FLAG_GENERATED : 0);
			writePart(out, parts.blocks());
			writePart(out, parts.rest());
			writePart(out, parts.surface());
		} catch (IOException e) {
			throw new IllegalStateException("in-memory write failed", e);
		}
		return bytes.toByteArray();
	}

	private static int length(byte[] part) {
		return part == null ? 0 : part.length;
	}

	private static void writePart(DataOutputStream out, byte[] part) throws IOException {
		if (part == null) {
			out.writeInt(ABSENT);
		} else {
			out.writeInt(part.length);
			out.write(part);
		}
	}

	/** The parts of {@code payload}, strictly (see the class comment). */
	public static Parts decode(byte[] payload) throws IOException {
		try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload))) {
			int version = in.readUnsignedByte();
			if (version != VERSION) {
				throw new IOException("cube payload version " + version + ", expected " + VERSION);
			}
			int flags = in.readUnsignedByte();
			if ((flags & ~FLAG_GENERATED) != 0) {
				throw new IOException("cube payload with unknown flags 0x" + Integer.toHexString(flags));
			}
			byte[] blocks = readPart(in, payload.length);
			byte[] rest = readPart(in, payload.length);
			byte[] surface = readPart(in, payload.length);
			if (in.read() != -1) {
				throw new IOException("trailing bytes after the cube payload");
			}
			return new Parts(blocks, rest, surface, (flags & FLAG_GENERATED) != 0);
		} catch (EOFException e) {
			throw new IOException("truncated cube payload", e);
		}
	}

	private static byte[] readPart(DataInputStream in, int payloadLength) throws IOException {
		int length = in.readInt();
		if (length == ABSENT) {
			return null;
		}
		if (length < 0 || length > payloadLength) {
			throw new IOException("cube payload part of length " + length);
		}
		byte[] part = new byte[length];
		in.readFully(part);
		return part;
	}
}
