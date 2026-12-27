/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.client.mixin;

import java.io.IOException;
import java.nio.file.Path;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.AlertScreen;
import net.minecraft.client.gui.screens.worldselection.WorldOpenFlows;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.storage.LevelStorageSource;

import io.github.leanderk007.deepworld.DeepWorld;
import io.github.leanderk007.deepworld.core.world.WorldMarkerGate;

/**
 * Singleplayer load-path gate for the DeepWorld world marker (client only).
 *
 * <p>Target: {@code WorldOpenFlows#openWorldLoadLevelData(LevelStorageAccess, Runnable)}, the single
 * funnel for opening an existing singleplayer world ({@code openWorld} calls it; the world list, the
 * title screen and QuickPlay all go through {@code openWorld}). At HEAD only the
 * {@code LevelStorageAccess} exists, so there is no {@code WorldStem} to close.
 *
 * <p>A world opens only if its marker is of this version's storage format, or if it is a vanilla
 * world, which the server converts before its levels are created ({@code MinecraftServerImportMixin},
 * everything-cubic step 25). Every refusal (a world of an older DeepWorld, a damaged marker) is an
 * alert screen, never a crash.
 *
 * <p>Vanilla re-enters this method once after its backup prompt. The gate is a read-only check, so
 * running it twice is harmless.
 *
 * <p>Runs on the render (client main) thread.
 */
@Mixin(WorldOpenFlows.class)
public abstract class WorldOpenFlowsMixin {

	@Shadow
	@Final
	private Minecraft minecraft;

	@Inject(
			method = "openWorldLoadLevelData(Lnet/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess;Ljava/lang/Runnable;)V",
			at = @At("HEAD"),
			cancellable = true)
	private void deepworld$gateExistingWorld(
			LevelStorageSource.LevelStorageAccess access,
			Runnable onFail,
			CallbackInfo ci) {
		Path root = access.getLevelDirectory().path();
		String message;
		try {
			WorldMarkerGate.Result result = WorldMarkerGate.checkExisting(root);
			if (!result.refused()) {
				if (result.needsImport()) {
					DeepWorld.LOGGER.info(result.message());
				}
				DeepWorld.leaveWorldNote(root);
				return;
			}
			message = result.message();
			DeepWorld.LOGGER.error(message);
		} catch (IOException e) {
			// Never guess, never load: an unreadable marker counts as a refusal.
			message = "Could not read the DeepWorld marker in '" + root + "': " + e.getMessage();
			DeepWorld.LOGGER.error(message, e);
		}
		this.deepworld$refuse(access, onFail, message);
		ci.cancel();
	}

	/**
	 * Same shape as vanilla's WorldOpenFlows#openWorldCheckVersionCompatibility: close the access,
	 * show an AlertScreen whose Back button runs onFail (returns to the previous screen).
	 */
	@Unique
	private void deepworld$refuse(LevelStorageSource.LevelStorageAccess access, Runnable onFail, String message) {
		access.safeClose();
		this.minecraft.gui.setScreen(new AlertScreen(
				onFail,
				Component.literal("DeepWorld cannot open this world").withColor(0xFF0000),
				Component.literal(message)));
	}
}
