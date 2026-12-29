/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld;

import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

import net.minecraft.core.Holder;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundClearDialogPacket;
import net.minecraft.network.protocol.common.ClientboundShowDialogPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.dialog.ActionButton;
import net.minecraft.server.dialog.CommonButtonData;
import net.minecraft.server.dialog.CommonDialogData;
import net.minecraft.server.dialog.DialogAction;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.dialog.action.StaticAction;
import net.minecraft.server.dialog.body.PlainMessage;
import net.minecraft.server.network.ConfigurationTask;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;

import io.github.leanderk007.deepworld.core.network.JoinRule;

/**
 * Refuses a client without DeepWorld with a dialog of Minecraft's own, which has a button that opens DeepWorld's page:
 * links in the text of the disconnect screen cannot be clicked. The task never completes, so the client never joins, and
 * it waits without a limit, as vanilla's code of conduct does. It ends when the player leaves, by the dialog's button
 * ({@code MissingModLeaveMixin}) or otherwise. The disconnect screen after the button names the page as text.
 *
 * <p>Started on the thread the configuration runs on; ticked on the server thread.
 */
public final class MissingModTask implements ConfigurationTask {

	private static final ConfigurationTask.Type TYPE = new ConfigurationTask.Type("deepworld:missing_mod");
	/** What the dialog's "Back to server list" button sends. */
	public static final Identifier LEAVE = Identifier.fromNamespaceAndPath("deepworld", "leave");
	/** One second, from closing the dialog to the disconnect. */
	private static final int LEAVE_TICKS = 20;

	private final ServerConfigurationPacketListenerImpl listener;
	private final String serverVersion;
	/** Ticks until the disconnect; 0 while the player has not chosen to leave. */
	private int leaving;

	MissingModTask(ServerConfigurationPacketListenerImpl listener, String serverVersion) {
		this.listener = listener;
		this.serverVersion = serverVersion;
	}

	@Override
	public void start(Consumer<Packet<?>> sender) {
		ActionButton open = new ActionButton(new CommonButtonData(Component.literal("Open GitHub"), CommonButtonData.DEFAULT_WIDTH),
				Optional.of(new StaticAction(new ClickEvent.OpenUrl(URI.create(JoinRule.PAGE)))));
		ActionButton leave = new ActionButton(new CommonButtonData(Component.translatable("gui.toMenu"), CommonButtonData.DEFAULT_WIDTH),
				Optional.of(new StaticAction(new ClickEvent.Custom(LEAVE, Optional.empty()))));
		// NONE: the dialog is still there when the player comes back from the page.
		CommonDialogData common = new CommonDialogData(Component.literal("DeepWorld is missing"), Optional.empty(), false, false, DialogAction.NONE,
				List.of(new PlainMessage(Component.literal(JoinRule.missingDeepWorld(serverVersion)), 300)), List.of());
		sender.accept(new ClientboundShowDialogPacket(Holder.direct(new MultiActionDialog(common, List.of(open, leave), Optional.empty(), 1))));
	}

	/**
	 * The player chose to leave: closes the dialog, then disconnects. The client notices a disconnect during configuration
	 * only while its connecting screen shows, which the dialog covers; and it drops what it has not handled yet once the
	 * connection is closed. So the two are a second apart. Server thread.
	 */
	public void leave() {
		if (leaving == 0) {
			leaving = LEAVE_TICKS;
			listener.send(ClientboundClearDialogPacket.INSTANCE);
		}
	}

	@Override
	public boolean tick() {
		if (leaving > 0 && --leaving == 0) {
			listener.disconnect(Component.literal(JoinRule.withoutDeepWorld(serverVersion)));
		}
		return false;
	}

	@Override
	public ConfigurationTask.Type type() {
		return TYPE;
	}
}
