/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */

package io.github.leanderk007.deepworld.core.world;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Reports whether a world folder holds vanilla region data. The DW-017 rule (a world with vanilla
 * region data and no DeepWorld marker is refused) is absolute, so this errs towards "yes":
 *
 * <ul>
 *   <li>It walks the whole world folder, to a bounded depth, so a dimension at any depth is found
 *       ({@code DIM-1}, {@code dimensions/<namespace>/<a>/<b>}, folders nested below the root).
 *   <li>Symlinks are followed (cycles are cut by a visited set of real paths).
 *   <li>A folder named {@code region} (any case) counts as vanilla if it holds any entry whose name
 *       ends in {@code .mca}, {@code .mcc} or {@code .mca.tmp} (any case).
 *   <li>An {@link IOException} (for example a permission-denied folder) always propagates; it is
 *       never read as "no vanilla data".
 * </ul>
 *
 * <p>Loader-independent: no Minecraft classes. Read-only.
 */
public final class VanillaWorldDetector {

    /** Deepest folder level scanned below the world root. Generous: vanilla uses at most 4. */
    static final int MAX_DEPTH = 12;

    private VanillaWorldDetector() {
    }

    /** Returns true if any vanilla region file exists in a {@code region} folder under the root. */
    public static boolean hasVanillaRegionData(Path worldRoot) throws IOException {
        if (!isDirectory(worldRoot)) {
            return false;
        }
        return scan(worldRoot, 0, new HashSet<>());
    }

    /**
     * The folders only DeepWorld writes, in every storage format it has had ({@code region3d/} in all of them):
     * an unmarked world holding one is a DeepWorld world that lost its marker, never a vanilla world.
     */
    private static final Set<String> DEEPWORLD_FOLDERS = Set.of("region3d", "entities3d", "poi3d", "entity_columns", "poi_columns");

    /**
     * Returns true if any folder DeepWorld writes its storage to ({@code region3d}, {@code entities3d},
     * {@code poi3d}, {@code entity_columns}, {@code poi_columns}; any case) exists under the root, at the
     * same depth and with the same symlink rules as {@link #hasVanillaRegionData}. Everything-cubic step 25:
     * what tells an unmarked DeepWorld world from a vanilla world to convert.
     */
    public static boolean hasDeepWorldStorage(Path worldRoot) throws IOException {
        if (!isDirectory(worldRoot)) {
            return false;
        }
        return scanForStorage(worldRoot, 0, new HashSet<>());
    }

    private static boolean scanForStorage(Path dir, int depth, Set<Path> visited) throws IOException {
        if (!visited.add(dir.toRealPath())) {
            return false; // symlink loop or already scanned
        }
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(dir)) {
            for (Path entry : entries) {
                if (!isDirectory(entry)) {
                    continue;
                }
                if (DEEPWORLD_FOLDERS.contains(entry.getFileName().toString().toLowerCase(Locale.ROOT))) {
                    return true;
                }
                if (depth < MAX_DEPTH && scanForStorage(entry, depth + 1, visited)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Like {@link Files#isDirectory} (follows symlinks), but an I/O error such as permission denied
     * propagates instead of reading as "not a directory". Only a missing target (for example a
     * dangling symlink) counts as "not a directory".
     */
    private static boolean isDirectory(Path path) throws IOException {
        try {
            return Files.readAttributes(path, BasicFileAttributes.class).isDirectory();
        } catch (NoSuchFileException e) {
            return false;
        }
    }

    /** Visited-set key: the same real folder is scanned again if reached under a different region-ness. */
    private record Visit(Path realPath, boolean isRegion) {
    }

    private static boolean scan(Path dir, int depth, Set<Visit> visited) throws IOException {
        boolean isRegion = dir.getFileName() != null
                && dir.getFileName().toString().equalsIgnoreCase("region");
        // Keyed by region-ness too: a real folder reached first under another name must still be
        // checked when it is reached again through a symlink called "region".
        if (!visited.add(new Visit(dir.toRealPath(), isRegion))) {
            return false; // symlink loop or already scanned
        }
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(dir)) {
            for (Path entry : entries) {
                if (isRegion && isVanillaRegionFile(entry)) { // may throw IOException
                    return true;
                }
                if (depth < MAX_DEPTH && isDirectory(entry) && scan(entry, depth + 1, visited)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isVanillaRegionFile(Path entry) throws IOException {
        if (isDirectory(entry)) {
            return false;
        }
        String name = entry.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".mca") || name.endsWith(".mcc") || name.endsWith(".mca.tmp");
    }
}
