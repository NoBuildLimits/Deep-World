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
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;

/**
 * Decides whether a world folder may be opened (load path) or marked (creation path) by DeepWorld.
 * Combines {@link DeepWorldMarker} and {@link VanillaWorldDetector}; never converts or regenerates
 * anything itself. Only a world marked with {@link DeepWorldMarker#CURRENT_FORMAT_VERSION} opens. A
 * vanilla world (no marker, no DeepWorld storage) is not refused: it is converted once before it
 * opens (everything-cubic step 25, Q0; {@link Verdict#VANILLA_IMPORT}), and only the conversion
 * ({@link #beginImport}, {@link #finishImport}) rewrites a marker. Worlds marked by an earlier
 * DeepWorld (formats 1 to 6) are told apart by their marker and stay refused (decision 4).
 *
 * <p>Loader-independent: no Minecraft classes. Not thread-safe per world folder; call from one
 * thread at a time.
 */
public final class WorldMarkerGate {

    private WorldMarkerGate() {
    }

    public enum Verdict {
        OK,
        NO_MARKER,
        FORMAT_TOO_NEW,
        /** Any format older than this version's, a world from DeepWorld 1.x among them. */
        FORMAT_TOO_OLD,
        MALFORMED,
        VANILLA_DATA_PRESENT,
        /**
         * A vanilla world, or one whose conversion was interrupted: converted from its vanilla files
         * before it opens (everything-cubic step 25, Q0). Not a refusal.
         */
        VANILLA_IMPORT
    }

    /**
     * Outcome of a gate check.
     *
     * @param foundFormatVersion the format version read from the marker, or {@code -1} if unknown
     * @param message a human-readable explanation (British English); empty for {@link Verdict#OK}
     */
    public record Result(Verdict verdict, int foundFormatVersion, String message) {
        /** True for every verdict except {@link Verdict#OK} and {@link Verdict#VANILLA_IMPORT}. */
        public boolean refused() {
            return verdict != Verdict.OK && verdict != Verdict.VANILLA_IMPORT;
        }

        /** Whether the world is to be converted from its vanilla files before it opens. */
        public boolean needsImport() {
            return verdict == Verdict.VANILLA_IMPORT;
        }
    }

    private static final String NOT_LOADED = "The world is neither loaded nor regenerated.";

    /** The load path: checks the marker of an existing world. */
    public static Result checkExisting(Path worldRoot) throws IOException {
        Optional<DeepWorldMarker> marker;
        try {
            marker = DeepWorldMarker.read(worldRoot);
        } catch (DeepWorldMarker.MalformedMarkerException e) {
            return new Result(Verdict.MALFORMED, -1, "The world folder '" + name(worldRoot)
                    + "' has an unreadable " + DeepWorldMarker.FILE_NAME + " (" + e.getMessage()
                    + "). Repair or restore the marker file. " + NOT_LOADED);
        }
        if (marker.isEmpty()) {
            // Every world DeepWorld ever stored is marked; storage of its own without a marker is a damaged DeepWorld
            // world, never a vanilla one, and converting it would mark old data as format 7.
            if (VanillaWorldDetector.hasDeepWorldStorage(worldRoot)) {
                return new Result(Verdict.NO_MARKER, -1, "The world folder '" + name(worldRoot)
                        + "' holds DeepWorld storage but has no " + DeepWorldMarker.FILE_NAME + " marker, so its"
                        + " storage format is unknown. Restore the marker file from a copy of the world. " + NOT_LOADED);
            }
            return new Result(Verdict.VANILLA_IMPORT, -1, "The world folder '" + name(worldRoot)
                    + "' is a vanilla world. DeepWorld converts it once into its own storage format (version "
                    + DeepWorldMarker.CURRENT_FORMAT_VERSION + ") with exactly the same blocks; the vanilla files are"
                    + " only read and are left as they are.");
        }
        int found = marker.get().formatVersion();
        int expected = DeepWorldMarker.CURRENT_FORMAT_VERSION;
        if (found > expected) {
            return new Result(Verdict.FORMAT_TOO_NEW, found, "The world folder '" + name(worldRoot)
                    + "' uses storage format version " + found + ", newer than this DeepWorld's version "
                    + expected + ". Open it with the DeepWorld version that saved it, or a newer one. " + NOT_LOADED);
        }
        if (found < expected && found >= 1 && found <= DeepWorldMarker.LAST_FORMAT_VERSION_OF_1_X) {
            return new Result(Verdict.FORMAT_TOO_OLD, found, "The world folder '" + name(worldRoot)
                    + "' is a world from DeepWorld 1.x (storage format version " + found + "). DeepWorld 2.0"
                    + " (storage format version " + expected + ") cannot open a world from DeepWorld 1.x;"
                    + " open it with DeepWorld 1.x instead. " + NOT_LOADED);
        }
        if (found >= DeepWorldMarker.FIRST_SECTION_IN_COLUMN_FORMAT_VERSION
                && found <= DeepWorldMarker.LAST_COLUMN_FORMAT_VERSION) {
            return new Result(Verdict.FORMAT_TOO_OLD, found, "The world folder '" + name(worldRoot)
                    + "' was saved by an earlier DeepWorld version (storage format version " + found
                    + "), which kept 16×16×16 sections inside full-height columns. This DeepWorld stores every"
                    + " 16×16×16 section on its own (storage format version " + expected
                    + ") and does not convert older worlds; open it with the DeepWorld version that saved it. "
                    + NOT_LOADED);
        }
        if (found == DeepWorldMarker.LAST_WHOLE_CHUNK_FORMAT_VERSION) {
            return new Result(Verdict.FORMAT_TOO_OLD, found, "The world folder '" + name(worldRoot)
                    + "' uses storage format version " + found + ", which stored whole chunks. This DeepWorld"
                    + " stores every 16×16×16 section on its own (storage format version " + expected
                    + ") and does not convert older worlds; open it with the DeepWorld build that saved it. "
                    + NOT_LOADED);
        }
        if (found < expected) {
            return new Result(Verdict.FORMAT_TOO_OLD, found, "The world folder '" + name(worldRoot)
                    + "' uses storage format version " + found + ", which no DeepWorld version writes; this"
                    + " DeepWorld opens only version " + expected + ". " + NOT_LOADED);
        }
        if (marker.get().setting(DeepWorldMarker.VANILLA_IMPORT_SETTING).isPresent()) {
            return new Result(Verdict.VANILLA_IMPORT, found, "The conversion of the vanilla world in the folder '"
                    + name(worldRoot) + "' did not finish; it starts again from the vanilla files, which are left"
                    + " as they are.");
        }
        return new Result(Verdict.OK, found, "");
    }

    /**
     * Everything-cubic step 25: marks a world that {@link #checkExisting} found to need the vanilla import as
     * being converted (format 7 with {@link DeepWorldMarker#VANILLA_IMPORT_SETTING}), before anything is
     * converted. A marker of an interrupted conversion is kept as it is.
     *
     * @throws IllegalStateException if the world does not need the import
     */
    public static void beginImport(Path worldRoot, String deepWorldVersion, LocalDate today) throws IOException {
        Result check = checkExisting(worldRoot);
        if (!check.needsImport()) {
            throw new IllegalStateException("The world folder '" + name(worldRoot) + "' is not a world to convert: "
                    + check.verdict() + " " + check.message());
        }
        if (DeepWorldMarker.read(worldRoot).isEmpty()) {
            new DeepWorldMarker(DeepWorldMarker.CURRENT_FORMAT_VERSION, deepWorldVersion, today,
                    Map.of(DeepWorldMarker.VANILLA_IMPORT_SETTING, "started")).write(worldRoot);
        }
    }

    /**
     * Everything-cubic step 25: marks a converted world as finished, so that it opens from now on: the setting
     * {@link #beginImport} wrote is removed, the rest of the marker kept.
     *
     * @throws IllegalStateException if no conversion was begun
     */
    public static void finishImport(Path worldRoot) throws IOException {
        Optional<DeepWorldMarker> marker = DeepWorldMarker.read(worldRoot);
        if (marker.isEmpty() || marker.get().formatVersion() != DeepWorldMarker.CURRENT_FORMAT_VERSION
                || marker.get().setting(DeepWorldMarker.VANILLA_IMPORT_SETTING).isEmpty()) {
            throw new IllegalStateException("No conversion of a vanilla world was begun in the folder '" + name(worldRoot) + "'");
        }
        marker.get().withoutSetting(DeepWorldMarker.VANILLA_IMPORT_SETTING).write(worldRoot);
    }

    /**
     * The creation path: marks a new world. An existing marker is checked, never overwritten. A
     * folder holding vanilla region data is refused without writing anything.
     */
    public static Result markNewWorld(Path worldRoot, String deepWorldVersion, LocalDate today) throws IOException {
        Result existing = checkExisting(worldRoot);
        // An unmarked folder without DeepWorld storage reads as a vanilla world to convert (VANILLA_IMPORT, no format
        // found); here it is a new world's folder. Anything marked is kept as it is, and is never overwritten.
        if (existing.verdict() != Verdict.VANILLA_IMPORT || existing.foundFormatVersion() != -1) {
            return existing;
        }
        if (VanillaWorldDetector.hasVanillaRegionData(worldRoot)) {
            return new Result(Verdict.VANILLA_DATA_PRESENT, -1, "The world folder '" + name(worldRoot)
                    + "' already contains vanilla region data, so it cannot become a DeepWorld world"
                    + " (expected storage format version " + DeepWorldMarker.CURRENT_FORMAT_VERSION
                    + "). Create the new world in an empty folder. " + NOT_LOADED);
        }
        new DeepWorldMarker(DeepWorldMarker.CURRENT_FORMAT_VERSION, deepWorldVersion, today).write(worldRoot);
        return new Result(Verdict.OK, DeepWorldMarker.CURRENT_FORMAT_VERSION, "");
    }

    private static String name(Path worldRoot) {
        Path n = worldRoot.getFileName();
        return n == null ? worldRoot.toString() : n.toString();
    }
}
