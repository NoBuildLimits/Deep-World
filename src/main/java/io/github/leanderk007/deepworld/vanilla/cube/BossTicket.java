/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */
package io.github.leanderk007.deepworld.vanilla.cube;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;

/**
 * One player-equivalent ticket that follows a boss, or the dragon fight's arena (everything-cubic step 22, decision 2,
 * Q10): while a player sees the boss bar, the cube it is in gets a player's loading and simulation levels
 * ({@link CubeTickets#addBoss}); it moves along from cube to cube, as a player's does, and goes once no player sees the
 * bar or the boss leaves the dimension. Server thread.
 */
public final class BossTicket {

	/** A boss with a ticket ({@code mixin.cube.EnderDragonCubeTicketMixin}, {@code mixin.cube.WitherBossCubeTicketMixin}). */
	public interface Owner {
		BossTicket deepworld$bossTicket();
	}

	/** Something with a boss bar ({@code mixin.cube.WitherBossCubeTicketMixin}, {@code mixin.cube.EnderDragonFightCubeMixin}). */
	public interface BossBar {
		/** Whether any player sees the boss bar (Q10: "near"). */
		boolean deepworld$bossBarSeen();
	}

	/** The dimension the ticket is in, or {@code null} while there is none. */
	private ServerLevel level;
	private long cube;

	/**
	 * The ticket goes when its boss is unloaded, killed, discarded or changes dimension (Fabric API's
	 * {@code ServerEntityEvents#ENTITY_UNLOAD}, which fires for every removal from a dimension).
	 */
	public static void register() {
		ServerEntityEvents.ENTITY_UNLOAD.register((entity, level) -> {
			if (entity instanceof Owner owner) {
				owner.deepworld$bossTicket().release();
			}
		});
	}

	/** Whether a player sees {@code boss}'s bar: the Wither's own, or the Ender Dragon's fight's (none without a fight). */
	public static boolean bossBarSeen(Entity boss) {
		if (boss instanceof EnderDragon dragon) {
			return dragon.getDragonFight() instanceof BossBar bar && bar.deepworld$bossBarSeen();
		}
		return boss instanceof BossBar bar && bar.deepworld$bossBarSeen();
	}

	/** Places the ticket at {@code pos}'s cube, or moves it there, if {@code seen}; otherwise lets it go. */
	public void follow(ServerLevel level, BlockPos pos, boolean seen) {
		if (!seen) {
			release();
			return;
		}
		long cube = SectionPos.asLong(pos);
		if (level == this.level && cube == this.cube) {
			return;
		}
		// The new cube first, so that the column ticket of a boss that stays in its column is kept, not taken and placed again.
		CubeQueries.tickets(level).addBoss(cube);
		release();
		this.level = level;
		this.cube = cube;
	}

	/** Lets the ticket go, if there is one. */
	public void release() {
		if (level != null) {
			CubeQueries.tickets(level).removeBoss(cube);
			level = null;
		}
	}
}
