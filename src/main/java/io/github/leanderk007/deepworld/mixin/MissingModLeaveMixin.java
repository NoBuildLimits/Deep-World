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

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.network.protocol.common.ServerboundCustomClickActionPacket;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;

import io.github.leanderk007.deepworld.MissingModTask;

/**
 * The "Back to server list" button of the dialog a client without DeepWorld gets ({@link MissingModTask}).
 *
 * <p>Target: {@code ServerCommonPacketListenerImpl#handleCustomClickAction}, before its call of
 * {@code MinecraftServer#handleCustomClickAction}. Reason: that call no longer knows who clicked. Only while a client
 * configures; the button exists nowhere else. Server thread.
 */
@Mixin(ServerCommonPacketListenerImpl.class)
public abstract class MissingModLeaveMixin {

	@Inject(method = "handleCustomClickAction(Lnet/minecraft/network/protocol/common/ServerboundCustomClickActionPacket;)V", cancellable = true,
			at = @At(value = "INVOKE", target = "Lnet/minecraft/server/MinecraftServer;handleCustomClickAction(Lnet/minecraft/resources/Identifier;Ljava/util/Optional;)V"))
	private void deepworld$leave(ServerboundCustomClickActionPacket packet, CallbackInfo ci) {
		if (packet.id().equals(MissingModTask.LEAVE) && (Object) this instanceof ServerConfigurationPacketListenerImpl listener
				&& ((ConfigurationTaskAccessor) listener).deepworld$currentTask() instanceof MissingModTask task) {
			task.leave();
			ci.cancel();
		}
	}
}
