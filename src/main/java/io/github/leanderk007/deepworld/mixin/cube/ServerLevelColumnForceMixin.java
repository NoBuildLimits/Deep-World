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

import java.util.concurrent.atomic.AtomicBoolean;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.logging.LogUtils;

import org.slf4j.Logger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;

/**
 * Everything-cubic step 21b (decision Q14): the column forced API is view-only.
 *
 * <p>Target: the {@code getChunk} call in {@code ServerLevel#setChunkForced}. Reason: vanilla loads the column's chunk
 * there; DeepWorld loads no terrain for column forcing, so the call is skipped. The FORCED ticket (added by the patched
 * {@code TicketStorage#updateChunkForced}) alone keeps the X/Z's 2D view alive; {@code setChunkForced(x, z, false)}
 * removes it and unforces every forced cube of that X/Z (done in the same patched method). A column hold is not saved,
 * so a mod that needs one after a restart calls the method again. (A column-forced ticket found on load is Minecraft's own,
 * of a converted world: {@code TicketStorage#forceSavedColumns} turns it into forced cubes.)
 * Also logs a warning, once per JVM, naming the caller. Server thread.
 */
@Mixin(ServerLevel.class)
abstract class ServerLevelColumnForceMixin {

	private static final Logger DEEPWORLD_LOGGER = LogUtils.getLogger();
	private static final AtomicBoolean DEEPWORLD_WARNED = new AtomicBoolean();

	@WrapOperation(method = "setChunkForced(JJZ)Z", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/server/level/ServerLevel;getChunk(JJ)Lnet/minecraft/world/level/chunk/LevelChunk;"))
	private LevelChunk deepworld$columnForcingLoadsNothing(ServerLevel level, long chunkX, long chunkZ, Operation<LevelChunk> original) {
		if (DEEPWORLD_WARNED.compareAndSet(false, true)) {
			// Skip this mixin's and ServerLevel's own frames: the first other frame is the mod (or command) that called.
			String caller = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE)
					.walk(frames -> frames
							.map(StackWalker.StackFrame::getDeclaringClass)
							.filter(c -> c != ServerLevelColumnForceMixin.class && c != ServerLevel.class)
							.findFirst()
							.map(Class::getName)
							.orElse("unknown"));
			DEEPWORLD_LOGGER.warn("DeepWorld: {} forced a column with ServerLevel#setChunkForced. DeepWorld loads no terrain for column forcing "
					+ "(it only keeps the X/Z's 2D view); use ServerLevel#setCubeForced(sectionX, sectionY, sectionZ, forced) to keep a 16x16x16 section loaded.", caller);
		}
		return null;
	}
}
