/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.compat;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.mixin.extensibility.IMixinConfig;
import org.spongepowered.asm.mixin.extensibility.IMixinErrorHandler;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Keeps the game starting when another mod's mixin no longer fits the game (Goal 5).
 *
 * <p>DeepWorld's game has {@code long} coordinates where vanilla has {@code int}s, so a method such as
 * {@code getNoiseBiome(int, int, int)} is {@code getNoiseBiome(long, long, long)}. A mixin of another
 * mod, Fabric API's among them, that injects into such a method by its vanilla signature cannot be
 * applied. Mixin's answer is to stop the game. This handler lets the game go on without that one
 * mixin, and says so once in the log: what the mixin added does not happen, nothing else changes.
 *
 * <p>DeepWorld's own mixins are never let through: one of those failing is a fault and stops the game.
 *
 * <p>Registered before the game's classes load (a pre-launch entrypoint); called on whichever thread
 * loads the class a mixin aims at.
 */
public final class OtherModsMixins implements PreLaunchEntrypoint, IMixinErrorHandler {

	private static final Logger LOGGER = LoggerFactory.getLogger("deepworld");
	private static final String OWN_PACKAGE = "io.github.leanderk007.deepworld.";
	private static final Set<String> SAID = ConcurrentHashMap.newKeySet();

	@Override
	public void onPreLaunch() {
		// First: on Minecraft's own jar nothing else of DeepWorld can work.
		PatchedGame.require();
		Mixins.registerErrorHandlerClass(OtherModsMixins.class.getName());
		int relaxed = relaxInjectorsOfOtherMods();
		LOGGER.info("DeepWorld: an injector of another mod's mixin that finds no target in DeepWorld's game is skipped instead of stopping the game ({} mixin configurations)", relaxed);
	}

	/**
	 * A mixin configuration may demand that each of its injectors finds a target ({@code defaultRequire}; Fabric API's
	 * do), and Mixin stops the game with an {@code Error} that no handler sees when one finds none, which is what happens
	 * to an injector aimed at a method whose signature DeepWorld's game widened. The demand is taken off the
	 * configurations of other mods. Mixin offers no way to do that, so its own fields are set (by name; if Mixin changes
	 * them, this does nothing and says so).
	 *
	 * @return how many configurations were relaxed
	 */
	private static int relaxInjectorsOfOtherMods() {
		int relaxed = 0;
		try {
			java.util.List<Object> configs = new java.util.ArrayList<>();
			for (org.spongepowered.asm.mixin.transformer.Config config : Mixins.getConfigs()) {
				configs.add(config.getConfig());
			}
			Object transformer = org.spongepowered.asm.mixin.MixinEnvironment.getCurrentEnvironment().getActiveTransformer();
			if (transformer != null) {
				Object processor = field(transformer, "processor");
				configs.addAll((java.util.List<?>) field(processor, "configs"));
				configs.addAll((java.util.List<?>) field(processor, "pendingConfigs"));
			}
			for (Object config : configs) {
				if (config instanceof IMixinConfig named && !named.getName().startsWith("deepworld")) {
					Object options = field(config, "injectorOptions");
					java.lang.reflect.Field require = options.getClass().getDeclaredField("defaultRequireValue");
					require.setAccessible(true);
					if (require.getInt(options) != 0) {
						require.setInt(options, 0);
						relaxed++;
					}
				}
			}
		} catch (ReflectiveOperationException | RuntimeException e) {
			LOGGER.warn("DeepWorld could not relax the injectors of other mods' mixins ({}); a mixin that does not fit DeepWorld's game may stop it", e.toString());
		}
		return relaxed;
	}

	private static Object field(Object owner, String name) throws ReflectiveOperationException {
		java.lang.reflect.Field field = owner.getClass().getDeclaredField(name);
		field.setAccessible(true);
		return field.get(owner);
	}

	@Override
	public ErrorAction onPrepareError(IMixinConfig config, Throwable th, IMixinInfo mixin, ErrorAction action) {
		return letThrough(mixin, th, null, action);
	}

	@Override
	public ErrorAction onApplyError(String targetClassName, Throwable th, IMixinInfo mixin, ErrorAction action) {
		return letThrough(mixin, th, targetClassName, action);
	}

	private static ErrorAction letThrough(IMixinInfo mixin, Throwable th, String target, ErrorAction action) {
		if (mixin == null || mixin.getClassName().startsWith(OWN_PACKAGE)) {
			return action;
		}
		if (SAID.add(mixin.getClassName() + " -> " + target)) {
			String reason = String.valueOf(th.getMessage());
			LOGGER.warn("DeepWorld: the mixin {} of another mod does not fit DeepWorld's game{} and is left out: {}", mixin.getClassName(),
					target == null ? "" : " (" + target + ")", reason.length() > 300 ? reason.substring(0, 300) + "..." : reason);
		}
		return ErrorAction.WARN;
	}
}
