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

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Where a dimension's generated range comes from (Goal 3, "Extent and generated range"): the test-only hook.
 *
 * <p>Since Goal 5 a dimension's <em>extent</em> is the key's whole Y range, in every
 * dimension; its <em>generated range</em> is its dimension type's height, what is generated. In
 * every real dimension the generated range is the dimension type's height, and this hook is
 * empty. DeepWorld's dev-only test mod fills it for its tall test dimensions, whose
 * dimension type reaches Y −2032 to 2031 while their generated range is their vanilla
 * counterpart's height (decided 17 November 2026), so that a test dimension generates
 * exactly what vanilla generates and every other cube of it lies outside the generated range.
 * Neither the game nor DeepWorld itself ever calls {@link #set}.
 *
 * <p>Plain Java, no Minecraft. Thread-safe.
 */
public final class TestGeneratedRanges {

	private static final Map<String, VerticalExtent> RANGES = new ConcurrentHashMap<>();

	private TestGeneratedRanges() {
	}

	/**
	 * Test-only: dimension {@code dimension} (its identifier, such as
	 * {@code deepworld_test:tall}) has the generated range {@code generatedRange}. Called by the test mod
	 * when it starts, before any level exists.
	 */
	public static void set(String dimension, VerticalExtent generatedRange) {
		RANGES.put(Objects.requireNonNull(dimension, "dimension"), Objects.requireNonNull(generatedRange, "generatedRange"));
	}

	/** Test-only: no dimension has a test generated range any more. */
	public static void clear() {
		RANGES.clear();
	}

	/**
	 * The generated range of dimension {@code dimension}, whose extent is {@code extent}: its
	 * test generated range if the test mod set one, else the extent itself.
	 *
	 * @throws IllegalArgumentException if a test generated range is set that is not inside the extent
	 */
	public static VerticalExtent rangeOf(String dimension, VerticalExtent extent) {
		Objects.requireNonNull(extent, "extent");
		VerticalExtent generatedRange = RANGES.get(dimension);
		if (generatedRange == null) {
			return extent;
		}
		if (!extent.contains(generatedRange)) {
			throw new IllegalArgumentException("the test generated range " + generatedRange + " of " + dimension + " is not inside its extent " + extent);
		}
		return generatedRange;
	}
}
