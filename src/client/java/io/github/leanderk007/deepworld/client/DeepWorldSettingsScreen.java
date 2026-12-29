/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.client;

import java.util.function.IntConsumer;
import java.util.function.IntFunction;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.layouts.HeaderAndFooterLayout;
import net.minecraft.client.gui.layouts.LayoutSettings;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import io.github.leanderk007.deepworld.core.world.WorldSettings;
import io.github.leanderk007.deepworld.vanilla.SettingsPayload;

/**
 * Options, DeepWorld: the settings of the world the player is in. Sent to the server as the screen closes, if changed;
 * only shown to a player who may not change them.
 */
public final class DeepWorldSettingsScreen extends Screen {

	private static final int WIDTH = 310;
	private static final int TEXT_COLOUR = 0xFFE0E0E0;
	private static final int WRONG_COLOUR = 0xFFFF5555;

	private enum VoidMode {
		VANILLA, CUSTOM, OFF;

		Component text() {
			return Component.translatable("deepworld.settings.void." + name().toLowerCase(java.util.Locale.ROOT));
		}
	}

	private final Screen lastScreen;
	private final WorldSettings before;
	private final int cores;
	private final boolean mayChange;
	private HeaderAndFooterLayout layout;

	private int verticalView;
	private VoidMode voidMode;
	/** The void depth while it is custom: the last number that was one. */
	private long voidDepth;
	private int verticalSimulation;
	private int threads;

	public DeepWorldSettingsScreen(Screen lastScreen, SettingsPayload payload, boolean mayChange) {
		super(Component.translatable("deepworld.settings.title"));
		this.lastScreen = lastScreen;
		this.before = payload.settings();
		this.cores = payload.cores();
		this.mayChange = mayChange;
		show(before);
	}

	private void show(WorldSettings settings) {
		verticalView = settings.verticalViewDistance();
		voidMode = settings.voidDepth() == WorldSettings.VOID_OFF ? VoidMode.OFF
				: settings.voidDepth() == WorldSettings.VANILLA_VOID_DEPTH ? VoidMode.VANILLA : VoidMode.CUSTOM;
		voidDepth = voidMode == VoidMode.CUSTOM ? settings.voidDepth() : WorldSettings.VANILLA_VOID_DEPTH;
		verticalSimulation = settings.verticalSimulationDistance();
		threads = settings.generationThreads();
	}

	private WorldSettings chosen() {
		long depth = switch (voidMode) {
			case VANILLA -> WorldSettings.VANILLA_VOID_DEPTH;
			case CUSTOM -> voidDepth;
			case OFF -> WorldSettings.VOID_OFF;
		};
		return WorldSettings.clamped(verticalView, depth, verticalSimulation, threads);
	}

	@Override
	protected void init() {
		layout = new HeaderAndFooterLayout(this);
		layout.addTitleHeader(title, font);
		LinearLayout rows = layout.addToContents(LinearLayout.vertical().spacing(6));
		if (!mayChange) {
			rows.addChild(new StringWidget(Component.translatable("deepworld.settings.read_only").withStyle(ChatFormatting.GRAY), font),
					LayoutSettings::alignHorizontallyCenter);
		}
		rows.addChild(distance("view", verticalView, value -> verticalView = value));
		addVoid(rows);
		rows.addChild(distance("simulation", verticalSimulation, value -> verticalSimulation = value));
		rows.addChild(setting(new Slider("threads", cores, Math.min(threads, cores), value -> value, value -> threads = value), "threads"));

		LinearLayout footer = layout.addToFooter(LinearLayout.horizontal().spacing(8));
		Button reset = footer.addChild(Button.builder(Component.translatable("controls.reset"), button -> {
			show(WorldSettings.DEFAULTS);
			rebuildWidgets();
		}).width(150).build());
		reset.active = mayChange;
		footer.addChild(Button.builder(CommonComponents.GUI_DONE, button -> onClose()).width(150).build());
		layout.visitWidgets(this::addRenderableWidget);
		repositionElements();
	}

	/** A slider of the default and every distance. */
	private AbstractWidget distance(String name, int value, IntConsumer change) {
		int steps = WorldSettings.MAX_DISTANCE - WorldSettings.MIN_DISTANCE + 1;
		return setting(new Slider(name, steps, value == 0 ? 0 : value - WorldSettings.MIN_DISTANCE + 1,
				step -> step == 0 ? 0 : step + WorldSettings.MIN_DISTANCE - 1, change), name);
	}

	private void addVoid(LinearLayout rows) {
		LinearLayout row = rows.addChild(LinearLayout.horizontal().spacing(8));
		EditBox blocks = new EditBox(font, 92, 20, Component.translatable("deepworld.settings.void.blocks"));
		blocks.setMaxLength(Long.toString(WorldSettings.MAX_VOID_DEPTH).length());
		blocks.setValue(Long.toString(voidDepth));
		blocks.setResponder(text -> {
			long depth;
			try {
				depth = Long.parseLong(text.trim());
			} catch (NumberFormatException e) {
				depth = -1;
			}
			boolean right = depth >= 0 && depth <= WorldSettings.MAX_VOID_DEPTH;
			blocks.setTextColor(right ? TEXT_COLOUR : WRONG_COLOUR);
			if (right) {
				voidDepth = depth;
			}
		});
		CycleButton<VoidMode> mode = CycleButton.<VoidMode>builder(VoidMode::text, voidMode).withValues(VoidMode.values()).create(0, 0, WIDTH - 100, 20,
				Component.translatable("deepworld.settings.void"), (button, value) -> {
					voidMode = value;
					blocks.setVisible(value == VoidMode.CUSTOM);
				});
		blocks.setVisible(voidMode == VoidMode.CUSTOM);
		blocks.setEditable(mayChange);
		row.addChild(setting(mode, "void"));
		row.addChild(blocks);
		blocks.setTooltip(Tooltip.create(Component.translatable("deepworld.settings.void.blocks")));
	}

	private <T extends AbstractWidget> T setting(T widget, String name) {
		widget.active = mayChange;
		widget.setTooltip(Tooltip.create(Component.translatable("deepworld.settings." + name + ".tooltip")));
		return widget;
	}

	@Override
	protected void repositionElements() {
		layout.arrangeElements();
	}

	@Override
	public void onClose() {
		if (mayChange && !chosen().equals(before)) {
			SettingsClient.change(chosen());
		}
		minecraft.gui.setScreen(lastScreen);
	}

	/** A slider over whole numbers: step 0, at the left, is the default. */
	private static final class Slider extends AbstractSliderButton {

		private final String name;
		private final int steps;
		private final IntFunction<Integer> valueOfStep;
		private final IntConsumer change;

		Slider(String name, int steps, int step, IntFunction<Integer> valueOfStep, IntConsumer change) {
			super(0, 0, WIDTH, 20, Component.empty(), (double) step / steps);
			this.name = name;
			this.steps = steps;
			this.valueOfStep = valueOfStep;
			this.change = change;
			updateMessage();
		}

		private int chosen() {
			return valueOfStep.apply((int) Math.round(value * steps));
		}

		@Override
		protected void updateMessage() {
			String key = "deepworld.settings." + name;
			setMessage(CommonComponents.optionNameValue(Component.translatable(key),
					chosen() == 0 ? Component.translatable(key + ".default") : Component.translatable(key + ".value", chosen())));
		}

		@Override
		protected void applyValue() {
			change.accept(chosen());
		}
	}
}
