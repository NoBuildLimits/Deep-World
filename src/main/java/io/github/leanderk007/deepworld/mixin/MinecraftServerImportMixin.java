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

import com.mojang.datafixers.DataFixer;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.core.RegistryAccess;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.levelgen.WorldGenSettings;
import net.minecraft.world.level.storage.LevelStorageSource;

import io.github.leanderk007.deepworld.DeepWorld;
import io.github.leanderk007.deepworld.core.world.WorldMarkerGate;
import io.github.leanderk007.deepworld.vanilla.VanillaImport;

/**
 * Everything-cubic step 25 (Q0): converts a vanilla world into DeepWorld's storage, once, before its levels exist.
 *
 * <p>Target: {@code MinecraftServer#createLevels()}, at HEAD. Reason: the first point of both the dedicated and the
 * integrated server where the world's registries (its dimensions and their generators), the DataFixer and the world
 * folder are known, vanilla's own file fixing of an older world's layout has run, and no level, and so no storage of
 * the world, is open yet. The gates ({@code MainMixin}, {@code WorldOpenFlowsMixin}) let a vanilla world through to
 * here; {@code ChunkMapMixin} refuses every level of a world whose conversion has not finished. Server thread.
 *
 * <p>The marker says "being converted" before the first cube is written and "format 7" once every dimension is
 * converted, so an interrupted conversion starts again from the vanilla files on the next start, which are only read.
 */
@Mixin(MinecraftServer.class)
public abstract class MinecraftServerImportMixin {

	@Shadow
	@Final
	protected LevelStorageSource.LevelStorageAccess storageSource;

	@Shadow
	public abstract RegistryAccess.Frozen registryAccess();

	@Shadow
	public abstract DataFixer getFixerUpper();

	@Shadow
	public abstract WorldGenSettings getWorldGenSettings();

	@Inject(method = "createLevels()V", at = @At("HEAD"))
	private void deepworld$importVanillaWorld(CallbackInfo ci) {
		Path root = this.storageSource.getLevelDirectory().path();
		try {
			WorldMarkerGate.Result gate = WorldMarkerGate.checkExisting(root);
			if (!gate.needsImport()) {
				return; // a DeepWorld world, or one ChunkMapMixin refuses with the gate's message
			}
			DeepWorld.LOGGER.info(gate.message());
			WorldMarkerGate.beginImport(root, DeepWorld.modVersion(), LocalDate.now());
			VanillaImport.run(this.storageSource, this.registryAccess(), this.getFixerUpper(), this.getWorldGenSettings().options().seed());
			WorldMarkerGate.finishImport(root);
		} catch (IOException e) {
			String message = "Could not convert the vanilla world in '" + root.getFileName() + "' into DeepWorld's storage: "
					+ e.getMessage() + ". The vanilla files are left as they are; the conversion starts again on the next start.";
			DeepWorld.LOGGER.error(message, e);
			throw new IllegalStateException(message, e);
		}
	}
}
