/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.mixin;

import java.nio.file.Path;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.level.chunk.storage.SectionStorage;
import net.minecraft.world.level.chunk.storage.SimpleRegionStorage;

import io.github.leanderk007.deepworld.core.storage.DeepWorldStorage;
import io.github.leanderk007.deepworld.core.storage.StoredData;
import io.github.leanderk007.deepworld.vanilla.CubeStorageBridge;
import io.github.leanderk007.deepworld.vanilla.DimensionStorages;
import io.github.leanderk007.deepworld.vanilla.PoiStorageOwner;

/**
 * The point-of-interest persistence seam: routes the POI data of a dimension through DeepWorld
 * storage ({@code poi3d/}, one part per 16×16×16 section, with no column part) instead of
 * vanilla's {@code poi/*.mca}.
 *
 * <p>Target class: vanilla's {@code SectionStorage}, the base class of {@code PoiManager}. Everything-cubic
 * step 18: the patched {@code SectionStorage} reads, marks dirty and saves its sections per cube through
 * its {@code CubeStorage}, which this mixin gives the {@code PoiManager} of a level when its DeepWorld
 * storage is opened ({@link CubeStorageBridge#cubeStorage}). Each cube's tag holds its own
 * {@code DataVersion} and is upgraded on its own, so cubes saved by different game versions in one X/Z
 * load side by side. {@code SectionStorage} no longer reads or writes columns through its
 * {@code SimpleRegionStorage}: no second path, no {@code .mca} fallback. Parsing, the upgrade of an
 * older tag and all of POI's in-memory bookkeeping stay vanilla's. COMPAT: another mod's subclass of
 * {@code SectionStorage} has no cube storage and fails to read or write.
 *
 * <p>The storage is opened by {@code ChunkMapMixin}, which creates the {@code PoiManager} and
 * knows the dimension folder, through {@link PoiStorageOwner}.
 *
 * <p>SAVE: this is the save path of every point of interest of every world.
 */
@Mixin(SectionStorage.class)
public abstract class PoiStorageMixin implements PoiStorageOwner {

	/** Set once by {@code ChunkMapMixin} for the {@code PoiManager} of a level; {@code null} for anything else. */
	@Unique
	private volatile DeepWorldStorage deepworld$poiStorage;

	@Override
	public void deepworld$openPoiStorage(Path dimensionRoot) {
		if (!((Object) this instanceof PoiManager)) {
			throw new IllegalStateException("Only the PoiManager keeps its data in DeepWorld's POI storage");
		}
		DeepWorldStorage storage = DimensionStorages.open(dimensionRoot, StoredData.POI);
		this.deepworld$poiStorage = storage;
		((SectionStorage<?, ?>) (Object) this).setCubeStorage(CubeStorageBridge.cubeStorage(storage));
	}

	@Override
	public DeepWorldStorage deepworld$poiStorage() {
		return this.deepworld$poiStorage;
	}

	/**
	 * Target: the {@code SimpleRegionStorage#close()} call in {@code close}. Reason: the DeepWorld
	 * storage is closed with it, on the normal and on the exception path alike. Server thread; waits
	 * for the final flush.
	 */
	@WrapOperation(
			method = "close()V",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/chunk/storage/SimpleRegionStorage;close()V"))
	private void deepworld$close(SimpleRegionStorage vanilla, Operation<Void> original) {
		try {
			original.call(vanilla);
		} finally {
			DimensionStorages.close(this.deepworld$poiStorage);
		}
	}
}
