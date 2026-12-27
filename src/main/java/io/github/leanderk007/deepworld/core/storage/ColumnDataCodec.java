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
 * The 2D data of one X/Z in storage format 7 (Q3), as {@link ColumnStorage}
 * stores it in {@code columns/}: what belongs to the X/Z as a whole and to no
 * single 16×16×16 section. Nothing of any cube is here, not even which cubes
 * exist (that is the {@link DeepRegionFile} header of {@code region3d/}).
 *
 * <ul>
 *   <li><b>Job status</b>: the state of the X/Z's generation job (Q1), an
 *       unsigned byte whose meanings the generation rules define
 *       ({@code core.world.GenerationJobs.Status}); 0 = no job has run here.
 *   <li><b>Surface index</b>: the X/Z's surface index (Q4), opaque here (the
 *       surface tracker's stored form), or absent.
 *   <li><b>Structures</b>: structure starts and references, opaque here (the
 *       vanilla layer writes them as gzip NBT in vanilla's own form), or absent.
 *       Where the job status says only structure data is stored, that is all the
 *       tag holds; for a generated X/Z it is the X/Z's whole chunk tag, which
 *       also carries vanilla's other per-X/Z chunk fields that Q11 keeps
 *       (inhabited time, …), but not the heightmaps: they are the surface
 *       index (everything-cubic step 15).
 * </ul>
 *
 * <p>Layout, big-endian: {@code byte} version {@value #VERSION}, {@code byte}
 * job status, then for the surface index and the structures in that order an
 * {@code int} length ({@code -1} = absent) and the bytes. Strict decode:
 * another version, a length below −1, truncation or trailing bytes is an
 * {@code IOException}.
 *
 * <p>SAVE: storage format 7. Plain Java, stateless, thread-safe.
 */
public final class ColumnDataCodec {

	/** Version byte of a 2D payload. SAVE: storage format 7. */
	public static final int VERSION = 1;

	/** Job status of an X/Z where no generation job has run. */
	public static final int NO_JOB = 0;

	private static final int ABSENT = -1;

	private ColumnDataCodec() {
	}

	/**
	 * The 2D data of one X/Z; the two opaque parts may be {@code null} (absent).
	 *
	 * @param jobStatus    the generation job's state, 0–255
	 * @param surfaceIndex the surface index's stored form, or {@code null}
	 * @param structures   the structure starts and references, or {@code null}
	 */
	public record ColumnData(int jobStatus, byte[] surfaceIndex, byte[] structures) {
		public ColumnData {
			if (jobStatus < 0 || jobStatus > 0xFF) {
				throw new IllegalArgumentException("job status " + jobStatus + " outside 0..255");
			}
		}

		@Override
		public boolean equals(Object other) {
			return other instanceof ColumnData(int otherStatus, byte[] otherSurface, byte[] otherStructures)
					&& jobStatus == otherStatus && Arrays.equals(surfaceIndex, otherSurface)
					&& Arrays.equals(structures, otherStructures);
		}

		@Override
		public int hashCode() {
			return (31 * jobStatus + Arrays.hashCode(surfaceIndex)) * 31 + Arrays.hashCode(structures);
		}

		@Override
		public String toString() {
			return "ColumnData[job status " + jobStatus + ", surface index " + describe(surfaceIndex)
					+ ", structures " + describe(structures) + "]";
		}

		private static String describe(byte[] part) {
			return part == null ? "absent" : part.length + " bytes";
		}
	}

	/** The payload holding {@code data}. */
	public static byte[] encode(ColumnData data) {
		int size = 2 + 8 + length(data.surfaceIndex()) + length(data.structures());
		ByteArrayOutputStream bytes = new ByteArrayOutputStream(size);
		try (DataOutputStream out = new DataOutputStream(bytes)) {
			out.writeByte(VERSION);
			out.writeByte(data.jobStatus());
			writePart(out, data.surfaceIndex());
			writePart(out, data.structures());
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

	/** The 2D data in {@code payload}, strictly (see the class comment). */
	public static ColumnData decode(byte[] payload) throws IOException {
		try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload))) {
			int version = in.readUnsignedByte();
			if (version != VERSION) {
				throw new IOException("2D payload version " + version + ", expected " + VERSION);
			}
			int jobStatus = in.readUnsignedByte();
			byte[] surfaceIndex = readPart(in, payload.length);
			byte[] structures = readPart(in, payload.length);
			if (in.read() != -1) {
				throw new IOException("trailing bytes after the 2D payload");
			}
			return new ColumnData(jobStatus, surfaceIndex, structures);
		} catch (EOFException e) {
			throw new IOException("truncated 2D payload", e);
		}
	}

	private static byte[] readPart(DataInputStream in, int payloadLength) throws IOException {
		int length = in.readInt();
		if (length == ABSENT) {
			return null;
		}
		if (length < 0 || length > payloadLength) {
			throw new IOException("2D payload part of length " + length);
		}
		byte[] part = new byte[length];
		in.readFully(part);
		return part;
	}
}
