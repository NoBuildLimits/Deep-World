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
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * The {@code deepworld.json} marker in a world's root folder: storage format version, DeepWorld
 * version and creation date. Marker present means DeepWorld storage is authoritative.
 *
 * <p>The three fields every marker has are fixed. Everything else in the file is a
 * <em>setting</em>: a name and a text value, kept exactly as found, also when this version does
 * not know the name, so that rewriting a marker never loses what another version put there.
 * The current format (7) has one setting of its own, {@value #VANILLA_IMPORT_SETTING}, present only while a vanilla
 * world is being converted (everything-cubic step 25); a marker of DeepWorld 1.1 names two ({@code frame},
 * {@code extent}), and is read only to be refused with the right message.
 *
 * <p>An absent file is reported as {@link Optional#empty()}; a file that exists but cannot be
 * understood throws {@link MalformedMarkerException}, so a damaged marker is never mistaken for
 * "no marker" (which would let a vanilla-world check misjudge the world).
 *
 * <p>Loader-independent: no Minecraft classes. Not thread-safe per world folder; call from one
 * thread at a time.
 */
public final class DeepWorldMarker {

    public static final String FILE_NAME = "deepworld.json";

    /**
     * Version of the on-disk storage format that new worlds are created with.
     *
     * <p>History: 1 = marker only, chunks still in vanilla's {@code region/*.mca} (never released);
     * 2 = every chunk in DeepWorld storage ({@code region3d/} and {@code columns/}), entities and
     * points of interest still in vanilla's {@code entities/} and {@code poi/} (DeepWorld 1.0);
     * 3 = entities and points of interest in DeepWorld storage too ({@code entities3d/},
     * {@code entity_columns/}, {@code poi3d/}, {@code poi_columns/}) (DeepWorld 1.1, which also
     * had frames, extents and a taller overworld); 4 = the folders of 3, with every position stored
     * as the game's own and the overworld at vanilla's height (DeepWorld 2.0.0, a chunk's block
     * states split off a whole-chunk tag); 5 = the folders of 4, every 16×16×16 section stored with
     * all of its data (blocks, biomes, light, block entities, ticks, post-processing) and the column
     * payload holding only the column's own data (Goal 3); 6 = the files of 5, with positions anywhere
     * in the key's range (Goal 5); 7 = every 16×16×16 section is a unit of storage on its own, with
     * the column files holding only 2D data and no {@code entity_columns/} or {@code poi_columns/}
     * (everything-cubic plan). Only 7 opens; a world marked
     * with anything else, 5 and 6 included, is refused, never upgraded, loaded or regenerated over.
     */
    public static final int CURRENT_FORMAT_VERSION = 7;

    /**
     * The setting a format-7 marker has while a vanilla world is being converted into DeepWorld's storage
     * (everything-cubic step 25, Q0). It is written before the first converted cube and removed once every
     * dimension is converted; a world marked with it is converted again from its vanilla files, never opened
     * half-converted. SAVE: storage format 7.
     */
    public static final String VANILLA_IMPORT_SETTING = "vanillaImport";

    /** The newest format that kept 16×16×16 sections inside full-height columns; refused by this build. */
    public static final int LAST_COLUMN_FORMAT_VERSION = 6;

    /** The first format of 16×16×16 sections stored with their own data inside columns (Goal 3); refused by this build. */
    public static final int FIRST_SECTION_IN_COLUMN_FORMAT_VERSION = 5;

    /** The newest format DeepWorld 1.x wrote; formats 1 to this are worlds from DeepWorld 1.x. */
    public static final int LAST_FORMAT_VERSION_OF_1_X = 3;

    /** The format DeepWorld 2.0.0 wrote before 16×16×16 sections became the unit of storage. */
    public static final int LAST_WHOLE_CHUNK_FORMAT_VERSION = 4;

    /** Whether this build can open a world marked with {@code formatVersion}. */
    public static boolean canOpen(int formatVersion) {
        return formatVersion == CURRENT_FORMAT_VERSION;
    }

    /** Thrown when {@code deepworld.json} exists but is not a valid marker. */
    public static final class MalformedMarkerException extends IOException {
        private static final long serialVersionUID = 1L;

        public MalformedMarkerException(String message) {
            super(message);
        }
    }

    private static final String FORMAT_VERSION = "formatVersion";
    private static final String DEEPWORLD_VERSION = "deepWorldVersion";
    private static final String CREATED = "created";

    private final int formatVersion;
    private final String deepWorldVersion;
    private final LocalDate created;
    /** Settings by name, sorted, unmodifiable. */
    private final Map<String, String> settings;

    public DeepWorldMarker(int formatVersion, String deepWorldVersion, LocalDate created) {
        this(formatVersion, deepWorldVersion, created, Map.of());
    }

    /**
     * @param settings the world's settings by name; a name is letters, digits, {@code _}, {@code -}
     *                 and {@code .}, starts with a letter and is none of the three fixed fields
     */
    public DeepWorldMarker(int formatVersion, String deepWorldVersion, LocalDate created, Map<String, String> settings) {
        if (deepWorldVersion == null || created == null || settings == null) {
            throw new IllegalArgumentException("deepWorldVersion, created and settings must not be null");
        }
        TreeMap<String, String> sorted = new TreeMap<>();
        for (Map.Entry<String, String> setting : settings.entrySet()) {
            String name = setting.getKey();
            if (name == null || !name.matches("[A-Za-z][A-Za-z0-9_.-]*") || name.equals(FORMAT_VERSION)
                    || name.equals(DEEPWORLD_VERSION) || name.equals(CREATED)) {
                throw new IllegalArgumentException("not a setting name: " + name);
            }
            if (setting.getValue() == null) {
                throw new IllegalArgumentException("setting " + name + " has no value");
            }
            sorted.put(name, setting.getValue());
        }
        this.formatVersion = formatVersion;
        this.deepWorldVersion = deepWorldVersion;
        this.created = created;
        this.settings = Collections.unmodifiableMap(sorted);
    }

    public int formatVersion() {
        return formatVersion;
    }

    public String deepWorldVersion() {
        return deepWorldVersion;
    }

    public LocalDate created() {
        return created;
    }

    /** The world's settings by name, sorted; never {@code null}. Names this version does not know are kept. */
    public Map<String, String> settings() {
        return settings;
    }

    /** The value of the setting {@code name}, if the marker has it. */
    public Optional<String> setting(String name) {
        return Optional.ofNullable(settings.get(name));
    }

    /** This marker without the setting {@code name}. */
    public DeepWorldMarker withoutSetting(String name) {
        TreeMap<String, String> changed = new TreeMap<>(settings);
        changed.remove(name);
        return new DeepWorldMarker(formatVersion, deepWorldVersion, created, changed);
    }

    /** This marker with the setting {@code name} set to {@code value}. */
    public DeepWorldMarker withSetting(String name, String value) {
        TreeMap<String, String> changed = new TreeMap<>(settings);
        changed.put(name, value);
        return new DeepWorldMarker(formatVersion, deepWorldVersion, created, changed);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof DeepWorldMarker m
                && m.formatVersion == formatVersion
                && m.deepWorldVersion.equals(deepWorldVersion)
                && m.created.equals(created)
                && m.settings.equals(settings);
    }

    @Override
    public int hashCode() {
        return ((formatVersion * 31 + deepWorldVersion.hashCode()) * 31 + created.hashCode()) * 31 + settings.hashCode();
    }

    @Override
    public String toString() {
        return "DeepWorldMarker[formatVersion=" + formatVersion + ", deepWorldVersion="
                + deepWorldVersion + ", created=" + created + (settings.isEmpty() ? "" : ", settings=" + settings) + "]";
    }

    /**
     * Reads the marker from a world root.
     *
     * @return the marker, or empty if {@code deepworld.json} does not exist
     * @throws MalformedMarkerException if the file exists but is invalid
     * @throws IOException on any other read failure
     */
    public static Optional<DeepWorldMarker> read(Path worldRoot) throws IOException {
        Path file = worldRoot.resolve(FILE_NAME);
        String text;
        try {
            text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        } catch (NoSuchFileException e) {
            return Optional.empty();
        }
        return Optional.of(parse(text));
    }

    /**
     * Writes the marker via a temp file forced to disk and a move, then forces the folder, so neither a crash nor a
     * power cut leaves a half-written or empty marker.
     */
    public void write(Path worldRoot) throws IOException {
        Files.createDirectories(worldRoot);
        Path file = worldRoot.resolve(FILE_NAME);
        Path tmp = worldRoot.resolve(FILE_NAME + ".tmp");
        try (java.nio.channels.FileChannel channel = java.nio.channels.FileChannel.open(tmp, java.nio.file.StandardOpenOption.CREATE,
                java.nio.file.StandardOpenOption.WRITE, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING)) {
            java.nio.ByteBuffer bytes = java.nio.ByteBuffer.wrap(toJson().getBytes(StandardCharsets.UTF_8));
            while (bytes.hasRemaining()) {
                channel.write(bytes);
            }
            channel.force(true);
        }
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
        io.github.leanderk007.deepworld.core.storage.DeepRegionFile.forceFolder(worldRoot);
    }

    String toJson() {
        StringBuilder json = new StringBuilder("{\n  \"formatVersion\": ").append(formatVersion)
                .append(",\n  \"deepWorldVersion\": ").append(quote(deepWorldVersion))
                .append(",\n  \"created\": ").append(quote(created.toString()));
        // Settings are always written as text, whatever they say.
        for (Map.Entry<String, String> setting : settings.entrySet()) {
            json.append(",\n  ").append(quote(setting.getKey())).append(": ").append(quote(setting.getValue()));
        }
        return json.append("\n}\n").toString();
    }

    private static String quote(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }

    // ---- minimal parser for a flat JSON object of string and integer values ----

    static DeepWorldMarker parse(String text) throws MalformedMarkerException {
        Map<String, Object> values = new Parser(text).parseObject();
        Integer fv = values.remove(FORMAT_VERSION) instanceof Integer i ? i : null;
        String dv = values.remove(DEEPWORLD_VERSION) instanceof String s ? s : null;
        String cr = values.remove(CREATED) instanceof String s ? s : null;
        if (fv == null || dv == null || cr == null) {
            throw new MalformedMarkerException(FILE_NAME
                    + " is missing or has wrong types for formatVersion, deepWorldVersion or created");
        }
        // Everything else is a setting, kept as text (a whole number is kept as its digits).
        Map<String, String> settings = new HashMap<>();
        values.forEach((name, value) -> settings.put(name, String.valueOf(value)));
        try {
            return new DeepWorldMarker(fv, dv, LocalDate.parse(cr), settings);
        } catch (DateTimeParseException e) {
            throw new MalformedMarkerException(FILE_NAME + " has an invalid created date: " + cr);
        } catch (IllegalArgumentException e) {
            throw new MalformedMarkerException(FILE_NAME + " has an entry that is " + e.getMessage());
        }
    }

    private static final class Parser {
        private final String s;
        private int pos;

        Parser(String s) {
            this.s = s;
        }

        Map<String, Object> parseObject() throws MalformedMarkerException {
            Map<String, Object> map = new HashMap<>();
            skipWs();
            expect('{');
            skipWs();
            if (peek() == '}') {
                pos++;
            } else {
                while (true) {
                    skipWs();
                    String key = parseString();
                    skipWs();
                    expect(':');
                    skipWs();
                    Object value = peek() == '"' ? parseString() : parseInt();
                    if (map.put(key, value) != null) {
                        throw fail("duplicate key " + key);
                    }
                    skipWs();
                    char c = next();
                    if (c == '}') {
                        break;
                    }
                    if (c != ',') {
                        throw fail("expected ',' or '}'");
                    }
                }
            }
            skipWs();
            if (pos != s.length()) {
                throw fail("trailing content");
            }
            return map;
        }

        private String parseString() throws MalformedMarkerException {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (true) {
                char c = next();
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    char e = next();
                    switch (e) {
                        case '"', '\\', '/' -> sb.append(e);
                        case 'n' -> sb.append('\n');
                        case 't' -> sb.append('\t');
                        case 'r' -> sb.append('\r');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'u' -> {
                            if (pos + 4 > s.length()) {
                                throw fail("truncated escape");
                            }
                            try {
                                sb.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
                            } catch (NumberFormatException ex) {
                                throw fail("bad unicode escape");
                            }
                            pos += 4;
                        }
                        default -> throw fail("bad escape");
                    }
                } else if (c < 0x20) {
                    throw fail("control character in string");
                } else {
                    sb.append(c);
                }
            }
        }

        private Integer parseInt() throws MalformedMarkerException {
            int start = pos;
            if (peek() == '-') {
                pos++;
            }
            while (pos < s.length() && Character.isDigit(s.charAt(pos))) {
                pos++;
            }
            try {
                return Integer.valueOf(s.substring(start, pos));
            } catch (NumberFormatException e) {
                throw fail("expected a string or integer value");
            }
        }

        private void skipWs() {
            while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) {
                pos++;
            }
        }

        private char peek() throws MalformedMarkerException {
            if (pos >= s.length()) {
                throw fail("unexpected end of file");
            }
            return s.charAt(pos);
        }

        private char next() throws MalformedMarkerException {
            char c = peek();
            pos++;
            return c;
        }

        private void expect(char c) throws MalformedMarkerException {
            if (next() != c) {
                throw fail("expected '" + c + "'");
            }
        }

        private MalformedMarkerException fail(String why) {
            return new MalformedMarkerException(FILE_NAME + " is malformed: " + why + " (at offset " + pos + ")");
        }
    }
}
