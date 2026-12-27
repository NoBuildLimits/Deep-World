/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */

package io.github.leanderk007.deepworld.build;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** File helpers shared by the patched-game tasks and the jar processor. */
final class GameFiles {
	/** Fixed entry time, so the same classes always give the same jar (and the same hash). */
	private static final long ENTRY_TIME = 315_532_800_000L; // 1980-01-01, the earliest a zip can hold

	private GameFiles() {
	}

	static String sha256(Path file) {
		try (InputStream in = Files.newInputStream(file)) {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			byte[] buffer = new byte[1 << 16];
			for (int n; (n = in.read(buffer)) > 0; ) {
				digest.update(buffer, 0, n);
			}
			return HexFormat.of().formatHex(digest.digest());
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	/** {@code net/minecraft/Foo$Bar.class} or {@code net/minecraft/Foo$Bar} → {@code net/minecraft/Foo}. */
	static String topLevel(String classNameOrEntry) {
		String name = classNameOrEntry.endsWith(".class")
				? classNameOrEntry.substring(0, classNameOrEntry.length() - ".class".length())
				: classNameOrEntry;
		int slash = name.lastIndexOf('/');
		int dollar = name.indexOf('$', slash + 1);
		return dollar < 0 ? name : name.substring(0, dollar);
	}

	/** {@code net/minecraft/Foo.java} (a path relative to the source root) → {@code net/minecraft/Foo}. */
	static String topLevelOfSource(String relativeSourcePath) {
		String path = relativeSourcePath.replace('\\', '/');
		if (!path.endsWith(".java")) {
			throw new IllegalArgumentException("not a Java source path: " + relativeSourcePath);
		}
		return path.substring(0, path.length() - ".java".length());
	}

	/** Every {@code .class} entry of a jar: entry name → bytes. */
	static SortedMap<String, byte[]> readClasses(Path jar) {
		SortedMap<String, byte[]> out = new TreeMap<>();
		try (ZipFile zip = new ZipFile(jar.toFile())) {
			for (Enumeration<? extends ZipEntry> e = zip.entries(); e.hasMoreElements(); ) {
				ZipEntry entry = e.nextElement();
				if (!entry.isDirectory() && entry.getName().endsWith(".class")) {
					try (InputStream in = zip.getInputStream(entry)) {
						out.put(entry.getName(), in.readAllBytes());
					}
				}
			}
		} catch (IOException e) {
			throw new UncheckedIOException("cannot read " + jar, e);
		}
		return out;
	}

	/** Writes a jar holding exactly these entries, in name order, with fixed times. */
	static void writeJar(Path jar, SortedMap<String, byte[]> entries) {
		try {
			Files.createDirectories(jar.getParent());
			Path temp = jar.resolveSibling(jar.getFileName() + ".tmp");
			try (OutputStream out = Files.newOutputStream(temp); ZipOutputStream zip = new ZipOutputStream(out)) {
				for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
					ZipEntry zipEntry = new ZipEntry(entry.getKey());
					zipEntry.setTime(ENTRY_TIME);
					zip.putNextEntry(zipEntry);
					zip.write(entry.getValue());
					zip.closeEntry();
				}
			}
			Files.move(temp, jar, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
		} catch (IOException e) {
			throw new UncheckedIOException("cannot write " + jar, e);
		}
	}

	/** Relative paths (with '/') of every regular file under {@code root} whose name ends with {@code suffix}. */
	static List<String> listFiles(Path root, String suffix) {
		if (!Files.isDirectory(root)) {
			return List.of();
		}
		try (Stream<Path> walk = Files.walk(root)) {
			List<String> out = new ArrayList<>();
			walk.filter(Files::isRegularFile)
					.map(p -> root.relativize(p).toString().replace('\\', '/'))
					.filter(p -> p.endsWith(suffix))
					.sorted()
					.forEach(out::add);
			return out;
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	static void deleteTree(Path root) {
		if (!Files.exists(root)) {
			return;
		}
		try {
			Files.walkFileTree(root, new SimpleFileVisitor<>() {
				@Override
				public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
					Files.delete(file);
					return FileVisitResult.CONTINUE;
				}

				@Override
				public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
					Files.delete(dir);
					return FileVisitResult.CONTINUE;
				}
			});
		} catch (IOException e) {
			throw new UncheckedIOException("cannot delete " + root, e);
		}
	}

	/** {@code path → sha256} for every file under {@code root}, as sorted text lines. */
	static SortedMap<String, String> manifest(Path root) {
		SortedMap<String, String> out = new TreeMap<>();
		for (String rel : listFiles(root, "")) {
			out.put(rel, sha256(root.resolve(rel)));
		}
		return out;
	}

	static void writeManifest(Path file, SortedMap<String, String> manifest) {
		StringBuilder sb = new StringBuilder();
		manifest.forEach((path, sha) -> sb.append(sha).append("  ").append(path).append('\n'));
		writeString(file, sb.toString());
	}

	static SortedMap<String, String> readManifest(Path file) {
		SortedMap<String, String> out = new TreeMap<>();
		if (!Files.exists(file)) {
			return out;
		}
		for (String line : readString(file).split("\n")) {
			if (!line.isEmpty()) {
				out.put(line.substring(66), line.substring(0, 64));
			}
		}
		return out;
	}

	static String readString(Path file) {
		try {
			return Files.readString(file, StandardCharsets.UTF_8);
		} catch (IOException e) {
			throw new UncheckedIOException("cannot read " + file, e);
		}
	}

	static void writeString(Path file, String text) {
		try {
			Files.createDirectories(file.getParent());
			Files.writeString(file, text, StandardCharsets.UTF_8);
		} catch (IOException e) {
			throw new UncheckedIOException("cannot write " + file, e);
		}
	}

	/** Non-blank, non-comment ({@code #}) lines of a list file; empty when the file does not exist. */
	static List<String> readList(Path file) {
		List<String> out = new ArrayList<>();
		if (file == null || !Files.exists(file)) {
			return out;
		}
		for (String line : readString(file).split("\n")) {
			String trimmed = line.strip();
			if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
				out.add(trimmed);
			}
		}
		return out;
	}
}
