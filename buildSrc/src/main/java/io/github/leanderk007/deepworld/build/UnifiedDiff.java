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

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A strict applier of one-file unified diffs: every context and removed line must match exactly, at
 * exactly the line the hunk names. No fuzz, no offset search: a patch that does not fit fails with the
 * line that differs, so a patch can never land somewhere it was not written for.
 */
final class UnifiedDiff {
	private static final Pattern HUNK = Pattern.compile("^@@ -(\\d+)(?:,(\\d+))? \\+(\\d+)(?:,(\\d+))? @@.*$");
	static final String DEV_NULL = "/dev/null";

	/** The result of applying a patch: the new text, or {@code null} when the patch deletes the file. */
	record Result(String text, boolean deleted) {
	}

	private UnifiedDiff() {
	}

	/**
	 * @param original the file's current text; {@code null} when it does not exist
	 * @param patch    the patch text ({@code --- }, {@code +++ }, hunks)
	 * @param name     what to call the patch in error messages
	 */
	static Result apply(String original, String patch, String name) {
		List<String> patchLines = split(patch).lines;
		int i = 0;
		while (i < patchLines.size() && !patchLines.get(i).startsWith("--- ")) {
			i++;
		}
		if (i + 1 >= patchLines.size() || !patchLines.get(i + 1).startsWith("+++ ")) {
			throw fail(name, "no '--- ' / '+++ ' header");
		}
		boolean creates = patchLines.get(i).substring(4).strip().equals(DEV_NULL);
		boolean deletes = patchLines.get(i + 1).substring(4).strip().equals(DEV_NULL);
		if (creates != (original == null)) {
			throw fail(name, creates ? "creates a file that already exists" : "patches a file that does not exist");
		}
		i += 2;

		Text old = split(original == null ? "" : original);
		List<String> out = new ArrayList<>();
		int pos = 0; // next unread line of old (0-based)
		boolean newEndsWithNewline = old.endsWithNewline;
		boolean anyHunk = false;
		while (i < patchLines.size()) {
			String header = patchLines.get(i);
			if (header.isEmpty() && i == patchLines.size() - 1) {
				break;
			}
			Matcher m = HUNK.matcher(header);
			if (!m.matches()) {
				throw fail(name, "line " + (i + 1) + ": expected a hunk header, found: " + header);
			}
			anyHunk = true;
			int oldStart = Integer.parseInt(m.group(1));
			int oldCount = m.group(2) == null ? 1 : Integer.parseInt(m.group(2));
			int newCount = m.group(4) == null ? 1 : Integer.parseInt(m.group(4));
			int start = oldCount == 0 ? oldStart : oldStart - 1;
			if (start < pos || start > old.lines.size()) {
				throw fail(name, "hunk '" + header + "' starts at old line " + (start + 1) + ", outside the file or before the previous hunk");
			}
			out.addAll(old.lines.subList(pos, start));
			pos = start;
			i++;
			int oldSeen = 0;
			int newSeen = 0;
			char last = 0;
			while (i < patchLines.size() && (oldSeen < oldCount || newSeen < newCount || patchLines.get(i).startsWith("\\"))) {
				String line = patchLines.get(i);
				char kind = line.isEmpty() ? ' ' : line.charAt(0);
				String text = line.isEmpty() ? "" : line.substring(1);
				switch (kind) {
					case ' ', '-' -> {
						if (pos >= old.lines.size() || !old.lines.get(pos).equals(text)) {
							String found = pos < old.lines.size() ? old.lines.get(pos) : "<end of file>";
							throw fail(name, "old line " + (pos + 1) + " differs:\n  patch: " + text + "\n  file:  " + found);
						}
						if (kind == ' ') {
							out.add(text);
							newSeen++;
						}
						pos++;
						oldSeen++;
					}
					case '+' -> {
						out.add(text);
						newSeen++;
					}
					case '\\' -> {
						// "\ No newline at end of file" belongs to the line before it.
						if (last == '+' || last == ' ') {
							newEndsWithNewline = false;
						}
					}
					default -> throw fail(name, "line " + (i + 1) + ": unexpected line: " + line);
				}
				last = kind == '\\' ? last : kind;
				if (kind == '+' && pos == old.lines.size()) {
					newEndsWithNewline = true;
				}
				i++;
			}
			if (oldSeen != oldCount || newSeen != newCount) {
				throw fail(name, "hunk '" + header + "' is truncated");
			}
		}
		if (!anyHunk) {
			throw fail(name, "no hunks");
		}
		out.addAll(old.lines.subList(pos, old.lines.size()));
		if (deletes) {
			if (!out.isEmpty()) {
				throw fail(name, "deletes a file but leaves " + out.size() + " lines");
			}
			return new Result(null, true);
		}
		StringBuilder sb = new StringBuilder();
		for (int k = 0; k < out.size(); k++) {
			sb.append(out.get(k));
			if (k < out.size() - 1 || newEndsWithNewline) {
				sb.append('\n');
			}
		}
		return new Result(sb.toString(), false);
	}

	private record Text(List<String> lines, boolean endsWithNewline) {
	}

	private static Text split(String text) {
		List<String> lines = new ArrayList<>(List.of(text.split("\n", -1)));
		boolean endsWithNewline = text.endsWith("\n");
		if (endsWithNewline || text.isEmpty()) {
			lines.removeLast();
		}
		return new Text(lines, endsWithNewline || text.isEmpty());
	}

	private static IllegalStateException fail(String name, String why) {
		return new IllegalStateException("Patch " + name + " does not apply: " + why);
	}
}
