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

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDate;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import net.minecraft.server.Main;
import net.minecraft.world.level.storage.LevelStorageSource;

import io.github.leanderk007.deepworld.DeepWorld;
import io.github.leanderk007.deepworld.core.world.WorldMarkerGate;

/**
 * Dedicated-server seam for the DeepWorld world marker.
 *
 * <p>Target: the single {@code LevelStorageSource#validateAndCreateAccess(String)} call in
 * {@code Main#main}. Reason: that is the first point where the world folder is known and open, before
 * any world data is read. Runs on the main thread before {@code MinecraftServer.spin}.
 *
 * <p>A new world is marked; an existing world opens only if its marker is of this version's storage
 * format, or if it is a vanilla world, which is converted before its levels are created
 * ({@code MinecraftServerImportMixin}, everything-cubic step 25). Everything else (a world of an older
 * DeepWorld, a damaged marker) is refused and the server stops with the gate's message.
 *
 * <p>Wrapping one call stays co-operative with other mods mixing into {@code Main#main}.
 */
@Mixin(Main.class)
public abstract class MainMixin {

	@WrapOperation(
			method = "main([Ljava/lang/String;)V",
			at = @At(
					value = "INVOKE",
					target = "Lnet/minecraft/world/level/storage/LevelStorageSource;validateAndCreateAccess(Ljava/lang/String;)Lnet/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess;"))
	private static LevelStorageSource.LevelStorageAccess deepworld$gateWorld(
			LevelStorageSource source, String levelId, Operation<LevelStorageSource.LevelStorageAccess> original) {
		LevelStorageSource.LevelStorageAccess access = original.call(source, levelId);
		Path root = access.getLevelDirectory().path();
		WorldMarkerGate.Result result;
		try {
			// hasWorldData() is vanilla's own existing-world vs creation branch.
			result = access.hasWorldData()
					? WorldMarkerGate.checkExisting(root)
					: WorldMarkerGate.markNewWorld(root, DeepWorld.modVersion(), LocalDate.now());
		} catch (IOException e) {
			String message = "Could not read or write the DeepWorld marker in '" + root + "': " + e.getMessage();
			DeepWorld.LOGGER.error(message, e);
			access.safeClose();
			throw new IllegalStateException(message, e);
		}
		if (result.refused()) {
			String message = result.message();
			DeepWorld.LOGGER.error(message);
			access.safeClose();
			// Main#main wraps this region in catch (Throwable), logs "Failed to start the minecraft server"
			// and returns: a clean shutdown with no crash-report file. That is the intended behaviour.
			throw new IllegalStateException(message);
		}
		DeepWorld.leaveWorldNote(root);
		return access;
	}
}
