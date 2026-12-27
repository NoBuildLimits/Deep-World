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
import java.time.LocalDate;
import java.util.Optional;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.screens.AlertScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.server.WorldStem;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.world.level.storage.LevelStorageSource;

import io.github.leanderk007.deepworld.DeepWorld;
import io.github.leanderk007.deepworld.core.world.WorldMarkerGate;

/**
 * Singleplayer creation-path seam for the DeepWorld world marker (client only).
 *
 * <p>Target: {@code Minecraft#doWorldLoad(...)}, whose trailing boolean is vanilla's new-world flag.
 * {@code WorldOpenFlows#createFreshLevel} and {@code #createLevelFromExistingSettings} pass {@code true}
 * (create-world screen, Re-create, demo world); {@code #openWorldDoLoad} passes {@code false}. This
 * mixin acts only on {@code true}; the load-path gate is {@code WorldOpenFlowsMixin}.
 *
 * <p>Runs on the render (client main) thread.
 */
@Mixin(Minecraft.class)
public abstract class MinecraftMixin {

	@Shadow
	public Gui gui;

	// HEAD is before disconnectWithProgressScreen() and before vanilla's own
	// access.saveDataTag(worldData), and both callers do nothing after the call, so cancelling here
	// leaves no half-started world behind.
	@Inject(
			method = "doWorldLoad(Lnet/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess;Lnet/minecraft/server/packs/repository/PackRepository;Lnet/minecraft/server/WorldStem;Ljava/util/Optional;Z)V",
			at = @At("HEAD"),
			cancellable = true)
	private void deepworld$markNewWorld(
			LevelStorageSource.LevelStorageAccess access,
			PackRepository packRepository,
			WorldStem worldStem,
			Optional<?> serverId,
			boolean newWorld,
			CallbackInfo ci) {
		if (!newWorld) {
			return;
		}
		Path root = access.getLevelDirectory().path();
		String message;
		try {
			WorldMarkerGate.Result result = WorldMarkerGate.markNewWorld(root, DeepWorld.modVersion(), LocalDate.now());
			if (!result.refused()) {
				DeepWorld.leaveWorldNote(root);
				return;
			}
			message = result.message();
			DeepWorld.LOGGER.error(message);
		} catch (IOException e) {
			message = "Could not write the DeepWorld marker in '" + root + "': " + e.getMessage();
			DeepWorld.LOGGER.error(message, e);
		}
		// Same clean-up as vanilla's WorldOpenFlows#lambda$openWorldCheckWorldStemCompatibility$1.
		worldStem.close();
		access.safeClose();
		this.gui.setScreen(new AlertScreen(
				() -> this.gui.setScreen(new TitleScreen()),
				Component.literal("DeepWorld cannot create this world").withColor(0xFF0000),
				Component.literal(message)));
		ci.cancel();
	}
}
