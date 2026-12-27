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

import com.llamalad7.mixinextras.sugar.Local;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.layouts.GridLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.network.chat.Component;

import io.github.leanderk007.deepworld.client.DeepWorldSettingsScreen;
import io.github.leanderk007.deepworld.client.SettingsClient;
import io.github.leanderk007.deepworld.vanilla.SettingsPayload;

/**
 * A DeepWorld button among the options (world settings).
 *
 * <p>Target: {@code OptionsScreen#init}, where the grid of buttons is full and goes into the layout. Reason: a button in
 * the grid is laid out with vanilla's, whatever the window's size.
 */
@Mixin(OptionsScreen.class)
abstract class OptionsScreenMixin {

	@Inject(method = "init()V", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/client/gui/layouts/HeaderAndFooterLayout;addToContents(Lnet/minecraft/client/gui/layouts/LayoutElement;)Lnet/minecraft/client/gui/layouts/LayoutElement;"))
	private void deepworld$addButton(CallbackInfo ci, @Local GridLayout.RowHelper helper) {
		Minecraft client = Minecraft.getInstance();
		Button button = helper.addChild(Button.builder(Component.translatable("deepworld.settings"), pressed -> {
			SettingsPayload settings = SettingsClient.current();
			if (settings != null) {
				client.gui.setScreen(new DeepWorldSettingsScreen((Screen) (Object) this, settings, SettingsClient.mayChange(client)));
			}
		}).build(), 2);
		if (SettingsClient.current() == null) {
			button.active = false;
			button.setTooltip(Tooltip.create(Component.translatable("deepworld.settings.no_world")));
		}
	}
}
