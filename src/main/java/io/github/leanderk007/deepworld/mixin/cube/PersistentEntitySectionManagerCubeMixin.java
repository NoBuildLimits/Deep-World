/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.mixin.cube;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.world.level.entity.EntityPersistentStorage;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;

import io.github.leanderk007.deepworld.vanilla.cube.CubeEntityStorage;

/**
 * Tells the entity storage when a cube's entities have left memory, so that its per-cube bookkeeping stays bounded by the
 * cubes in memory instead of growing with every cube ever loaded.
 */
@Mixin(PersistentEntitySectionManager.class)
abstract class PersistentEntitySectionManagerCubeMixin {

	@Shadow
	@Final
	private EntityPersistentStorage<?> permanentStorage;

	/**
	 * Target: the patched {@code processCubeUnload(long)} (everything-cubic step 18), at RETURN. Reason: when it answers
	 * true the cube's entities are stored and its load status is gone; the storage may then forget that the cube is empty
	 * (a forgotten cube only costs one storage read when it loads again). Server thread.
	 */
	@Inject(method = "processCubeUnload(J)Z", at = @At("RETURN"))
	private void deepworld$forgetUnloadedCube(long cubeKey, CallbackInfoReturnable<Boolean> cir) {
		if (cir.getReturnValueZ() && this.permanentStorage instanceof CubeEntityStorage storage) {
			storage.deepworld$cubeEntitiesUnloaded(cubeKey);
		}
	}
}
