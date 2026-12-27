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

import java.util.Collections;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * The canonical string form of a block state, as written into the palette of a
 * section payload ({@link SectionPayloadCodec}): {@code name} when the state
 * has no properties, {@code name[k=v,k2=v2]} with keys in ascending order
 * otherwise.
 *
 * <p><strong>SAVE:</strong> this string is stored on disk in every section
 * payload. Changing the form later invalidates every palette already written.
 *
 * <p>Plain Java, no Minecraft or loader dependency. Stateless and thread-safe.
 */
public final class BlockStateKey {

	private BlockStateKey() {
	}

	/** A parsed key: the block name and its properties in ascending key order. */
	public record Parsed(String name, SortedMap<String, String> properties) {
	}

	/**
	 * Formats a block state.
	 *
	 * @throws IllegalArgumentException if the name, a key or a value is empty or
	 *         contains one of the characters {@code [ ] = ,}
	 */
	public static String format(String name, SortedMap<String, String> properties) {
		checkToken(name, "name");
		if (properties.isEmpty()) {
			return name;
		}
		StringBuilder out = new StringBuilder(name).append('[');
		boolean first = true;
		// Natural-order copy: ascending keys whatever comparator the caller's map uses.
		// (new TreeMap<>(sortedMap) would inherit that comparator.)
		TreeMap<String, String> ascending = new TreeMap<>();
		ascending.putAll(properties);
		for (Map.Entry<String, String> entry : ascending.entrySet()) {
			checkToken(entry.getKey(), "property key");
			checkToken(entry.getValue(), "property value");
			if (!first) {
				out.append(',');
			}
			first = false;
			out.append(entry.getKey()).append('=').append(entry.getValue());
		}
		return out.append(']').toString();
	}

	/**
	 * The exact inverse of {@link #format}.
	 *
	 * @throws IllegalArgumentException on anything malformed: empty name, missing
	 *         bracket, missing {@code =}, duplicate key, empty key or value,
	 *         trailing characters
	 */
	public static Parsed parse(String key) {
		int open = key.indexOf('[');
		if (open < 0) {
			checkToken(key, "name");
			return new Parsed(key, Collections.emptySortedMap());
		}
		String name = key.substring(0, open);
		checkToken(name, "name");
		int close = key.indexOf(']', open);
		if (close < 0) {
			throw new IllegalArgumentException("Missing closing bracket in block state '" + key + "'");
		}
		if (close != key.length() - 1) {
			throw new IllegalArgumentException("Trailing characters in block state '" + key + "'");
		}
		TreeMap<String, String> properties = new TreeMap<>();
		// The limit of -1 keeps trailing empty parts, so "a[k=v,]" is rejected.
		for (String part : key.substring(open + 1, close).split(",", -1)) {
			int equals = part.indexOf('=');
			if (equals < 0) {
				throw new IllegalArgumentException("Missing '=' in block state '" + key + "'");
			}
			String k = part.substring(0, equals);
			String v = part.substring(equals + 1);
			checkToken(k, "property key");
			checkToken(v, "property value");
			if (properties.put(k, v) != null) {
				throw new IllegalArgumentException("Duplicate property '" + k + "' in block state '" + key + "'");
			}
		}
		return new Parsed(name, Collections.unmodifiableSortedMap(properties));
	}

	private static void checkToken(String token, String what) {
		if (token == null || token.isEmpty()) {
			throw new IllegalArgumentException("Empty " + what + " in block state");
		}
		for (int i = 0; i < token.length(); i++) {
			char c = token.charAt(i);
			if (c == '[' || c == ']' || c == '=' || c == ',') {
				throw new IllegalArgumentException("Illegal character '" + c + "' in " + what + " '" + token + "'");
			}
		}
	}
}
