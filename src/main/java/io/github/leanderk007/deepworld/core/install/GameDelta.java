/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.core.install;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * The difference between Minecraft's own jar and DeepWorld's game, and how to put the two together.
 *
 * <p>DeepWorld changes the game's position types, which a mixin cannot do, so it runs on a game recompiled from
 * patched sources ({@code patches/}). That game cannot be shipped: it is Minecraft. What ships is this delta: for each
 * class of DeepWorld's game, its bytes deflated against the same class of Minecraft's jar as the dictionary, so that
 * only what differs is in the file; a class is made again only from the jar the player already has. Applying the delta
 * to that jar gives DeepWorld's game jar, checked class by class against the hashes in the delta.
 *
 * <p>File: {@code "DWGD"}, int version (1), UTF Minecraft version, int entry count, then per entry: UTF path in the
 * jar, byte side (0 both, 1 client only), byte kind (0 deflated against Minecraft's entry of the same path, 1 deflated
 * alone: Minecraft has no such entry), for kind 0 the SHA-256 of Minecraft's entry, the SHA-256 of the result, int
 * length of the result, int length of the deflated bytes, the deflated bytes. Big-endian.
 *
 * <p>Plain Java, no Minecraft, no loader. Not thread-safe; nothing here is shared.
 */
public final class GameDelta {

	private static final byte[] MAGIC = "DWGD".getBytes(StandardCharsets.US_ASCII);
	private static final int VERSION = 1;
	/**
	 * Deflate looks back a little less than 32 KiB, so of a longer original only that much can serve as the dictionary:
	 * its start, which lines up with the start of the changed class (the constant pool, where most of a class is).
	 */
	private static final int DICTIONARY_LIMIT = 32_000;

	/** The entry of a game jar made by {@link #apply} that holds the {@link #fingerprint} of the delta it was made from. */
	public static final String FINGERPRINT_ENTRY = "META-INF/deepworld-game-delta.sha256";

	public static final int SIDE_BOTH = 0;
	public static final int SIDE_CLIENT = 1;

	private GameDelta() {
	}

	/** Thrown when a jar is not the one the delta was made for, or the delta is damaged. */
	public static final class MismatchException extends IOException {
		private static final long serialVersionUID = 1L;

		public MismatchException(String message) {
			super(message);
		}
	}

	/**
	 * Writes the delta that turns Minecraft's entries into DeepWorld's.
	 *
	 * @param minecraft        Minecraft's entries by path (client and server jars together)
	 * @param deepWorld        the entries of DeepWorld's game by path
	 * @param clientOnly       the paths that exist on the client only
	 * @param minecraftVersion the Minecraft version the delta is for
	 */
	public static void write(Map<String, byte[]> minecraft, Map<String, byte[]> deepWorld, java.util.Set<String> clientOnly,
			String minecraftVersion, OutputStream target) throws IOException {
		DataOutputStream out = new DataOutputStream(target);
		out.write(MAGIC);
		out.writeInt(VERSION);
		out.writeUTF(minecraftVersion);
		List<String> paths = new ArrayList<>();
		for (Map.Entry<String, byte[]> entry : new TreeMap<>(deepWorld).entrySet()) {
			byte[] original = minecraft.get(entry.getKey());
			if (original == null || !Arrays.equals(original, entry.getValue())) {
				paths.add(entry.getKey());
			}
		}
		out.writeInt(paths.size());
		for (String path : paths) {
			byte[] original = minecraft.get(path);
			byte[] result = deepWorld.get(path);
			out.writeUTF(path);
			out.writeByte(clientOnly.contains(path) ? SIDE_CLIENT : SIDE_BOTH);
			out.writeByte(original == null ? 1 : 0);
			if (original != null) {
				out.write(sha256(original));
			}
			out.write(sha256(result));
			byte[] deflated = deflate(result, original);
			out.writeInt(result.length);
			out.writeInt(deflated.length);
			out.write(deflated);
		}
		out.flush();
	}

	/** The SHA-256 of a delta, in hex: which build of DeepWorld's game a jar made from it is. */
	public static String fingerprint(byte[] delta) {
		return java.util.HexFormat.of().formatHex(sha256(delta));
	}

	/** The {@link #fingerprint} of the delta the game on {@code loader}'s class path was made from, or null (not made by {@link #apply}). */
	public static String fingerprintOf(ClassLoader loader) {
		try (InputStream in = loader.getResourceAsStream(FINGERPRINT_ENTRY)) {
			return in == null ? null : new String(in.readAllBytes(), StandardCharsets.US_ASCII).strip();
		} catch (IOException e) {
			return null;
		}
	}

	/** The Minecraft version a delta is for. */
	public static String minecraftVersion(byte[] delta) throws IOException {
		return header(new DataInputStream(new ByteArrayInputStream(delta)));
	}

	private static String header(DataInputStream in) throws IOException {
		byte[] magic = new byte[MAGIC.length];
		in.readFully(magic);
		if (!Arrays.equals(magic, MAGIC)) {
			throw new MismatchException("not a DeepWorld game delta");
		}
		int version = in.readInt();
		if (version != VERSION) {
			throw new MismatchException("a DeepWorld game delta of version " + version + "; this DeepWorld reads version " + VERSION);
		}
		return in.readUTF();
	}

	/**
	 * Applies a delta to Minecraft's jar.
	 *
	 * @param minecraftJar Minecraft's own client jar, or its server jar (the inner one, not the bundle)
	 * @param client       whether the jar is the client's (the client-only entries are then made too)
	 * @param target       where DeepWorld's game jar is written
	 * @return how many entries were made from the delta
	 * @throws MismatchException if the jar is not the one the delta was made for
	 */
	public static int apply(InputStream minecraftJar, byte[] delta, boolean client, OutputStream target) throws IOException {
		Map<String, byte[]> entries = readJar(minecraftJar);
		DataInputStream in = new DataInputStream(new ByteArrayInputStream(delta));
		String minecraftVersion = header(in);
		int count = in.readInt();
		int made = 0;
		for (int i = 0; i < count; i++) {
			String path = in.readUTF();
			int side = in.readUnsignedByte();
			int kind = in.readUnsignedByte();
			byte[] originalHash = null;
			if (kind == 0) {
				originalHash = new byte[32];
				in.readFully(originalHash);
			}
			byte[] resultHash = new byte[32];
			in.readFully(resultHash);
			int length = in.readInt();
			byte[] deflated = new byte[in.readInt()];
			in.readFully(deflated);
			if (side == SIDE_CLIENT && !client) {
				continue;
			}
			byte[] original = entries.get(path);
			if (kind == 0) {
				if (original == null) {
					throw new MismatchException("the jar has no " + path + ": it is not Minecraft " + minecraftVersion + "'s " + (client ? "client" : "server") + " jar");
				}
				if (Arrays.equals(sha256(original), resultHash)) {
					// Already DeepWorld's (the delta applied to its own result).
					made++;
					continue;
				}
				if (!Arrays.equals(sha256(original), originalHash)) {
					throw new MismatchException(path + " in the jar is not Minecraft " + minecraftVersion + "'s: the jar is another version or was changed");
				}
			}
			byte[] result = inflate(deflated, kind == 0 ? original : null, length);
			if (!Arrays.equals(sha256(result), resultHash)) {
				throw new MismatchException(path + " did not come out as DeepWorld's: the delta is damaged");
			}
			entries.put(path, result);
			made++;
		}
		entries.put(FINGERPRINT_ENTRY, fingerprint(delta).getBytes(StandardCharsets.US_ASCII));
		try (ZipOutputStream zip = new ZipOutputStream(target)) {
			for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
				String name = entry.getKey();
				// The jar's signature is Mojang's over its own classes; it does not hold for the changed ones.
				if (name.startsWith("META-INF/") && (name.endsWith(".SF") || name.endsWith(".RSA") || name.endsWith(".DSA") || name.endsWith(".EC"))) {
					continue;
				}
				byte[] bytes = name.equals("META-INF/MANIFEST.MF") ? withoutDigests(entry.getValue()) : entry.getValue();
				ZipEntry zipEntry = new ZipEntry(name);
				zipEntry.setTime(0L);
				zip.putNextEntry(zipEntry);
				zip.write(bytes);
				zip.closeEntry();
			}
		}
		return made;
	}

	/** A jar's entries by path, in the jar's order; directories left out. */
	public static Map<String, byte[]> readJar(InputStream jar) throws IOException {
		Map<String, byte[]> entries = new LinkedHashMap<>();
		try (ZipInputStream zip = new ZipInputStream(jar)) {
			for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
				if (!entry.isDirectory()) {
					entries.put(entry.getName(), zip.readAllBytes());
				}
			}
		}
		return entries;
	}

	/** A jar's entries by path. */
	public static Map<String, byte[]> readJar(Path jar) throws IOException {
		try (InputStream in = Files.newInputStream(jar)) {
			return readJar(in);
		}
	}

	/** The manifest's main section only: the sections per entry hold the digests of the signature. */
	private static byte[] withoutDigests(byte[] manifest) {
		String text = new String(manifest, StandardCharsets.UTF_8).replace("\r\n", "\n");
		int end = text.indexOf("\n\n");
		return ((end < 0 ? text.strip() : text.substring(0, end)) + "\n").replace("\n", "\r\n").getBytes(StandardCharsets.UTF_8);
	}

	private static byte[] dictionary(byte[] original) {
		return original.length <= DICTIONARY_LIMIT ? original : Arrays.copyOf(original, DICTIONARY_LIMIT);
	}

	private static byte[] deflate(byte[] bytes, byte[] original) {
		Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION, true);
		try {
			if (original != null && original.length > 0) {
				deflater.setDictionary(dictionary(original));
			}
			deflater.setInput(bytes);
			deflater.finish();
			ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, bytes.length / 4));
			byte[] buffer = new byte[8192];
			while (!deflater.finished()) {
				out.write(buffer, 0, deflater.deflate(buffer));
			}
			return out.toByteArray();
		} finally {
			deflater.end();
		}
	}

	private static byte[] inflate(byte[] deflated, byte[] original, int length) throws IOException {
		if (length < 0 || length > 64 * 1024 * 1024) {
			throw new MismatchException("an entry of " + length + " bytes: the delta is damaged");
		}
		Inflater inflater = new Inflater(true);
		try {
			if (original != null && original.length > 0) {
				inflater.setDictionary(dictionary(original));
			}
			// A raw stream needs a byte after its end.
			inflater.setInput(Arrays.copyOf(deflated, deflated.length + 1));
			byte[] result = new byte[length];
			int at = 0;
			while (at < length) {
				int read = inflater.inflate(result, at, length - at);
				if (read == 0 && (inflater.finished() || inflater.needsInput() || inflater.needsDictionary())) {
					break;
				}
				at += read;
			}
			if (at != length) {
				throw new MismatchException("an entry came out " + at + " bytes long, not " + length + ": the delta is damaged");
			}
			return result;
		} catch (DataFormatException e) {
			throw new MismatchException("an entry does not inflate (" + e.getMessage() + "): the delta is damaged");
		} finally {
			inflater.end();
		}
	}

	static byte[] sha256(byte[] bytes) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(bytes);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
