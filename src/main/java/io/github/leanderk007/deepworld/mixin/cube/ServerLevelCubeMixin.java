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

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.TickRateManager;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import net.minecraft.world.level.entity.Visibility;
import net.minecraft.world.level.levelgen.Heightmap;

import io.github.leanderk007.deepworld.vanilla.cube.CubeEntitySections;
import io.github.leanderk007.deepworld.vanilla.cube.CubeQueries;
import io.github.leanderk007.deepworld.vanilla.cube.CubeTickets;

/**
 * Entities (Goal 3 step 8c: ticking; step 8f: visibility; everything-cubic step 18: loading and storing per cube), random ticks, weather and scheduled ticks
 * (step 8e; everything-cubic step 17) per cube.
 *
 * <p>Targets: {@code ServerLevel#isPositionEntityTicking} and the entity gate in {@code tick}
 * ({@code lambda$tick$0}, the {@code entityTickList} loop: {@code inEntityTickingRange} of the
 * entity's chunk). Reason: both answer per column; in the extent the entity's cube decides alone (every
 * cube has its own levels, everything-cubic step 6). Outside the extent vanilla's answer stands. Server thread.
 */
@Mixin(ServerLevel.class)
abstract class ServerLevelCubeMixin implements CubeEntitySections {

	@org.spongepowered.asm.mixin.Shadow
	@org.spongepowered.asm.mixin.Final
	private PersistentEntitySectionManager<Entity> entityManager;

	@Override
	public void deepworld$updateCubeEntities(long cubeKey, Visibility visibility) {
		// everything-cubic step 18: the manager loads, stores and shows entities per cube (patched PersistentEntitySectionManager).
		this.entityManager.updateCubeStatus(cubeKey, visibility);
	}

	@Override
	public boolean deepworld$areCubeEntitiesLoaded(long cubeKey) {
		return this.entityManager.areCubeEntitiesLoaded(cubeKey);
	}

	@ModifyReturnValue(method = "isPositionEntityTicking(Lnet/minecraft/core/BlockPos;)Z", at = @At("RETURN"))
	private boolean deepworld$cubeEntityTicking(boolean ticking, BlockPos pos) {
		ServerLevel self = (ServerLevel) (Object) this;
		if (CubeQueries.hasCube(self, pos.getY())) {
			// The cube alone decides, not its column (step 8f; everything-cubic step 6: every cube has its own levels).
			return this.entityManager.canPositionTick(pos) && CubeQueries.simulates(self, pos.getX(), pos.getY(), pos.getZ(), CubeTickets.ENTITY_TICKING);
		}
		return ticking;
	}

	/**
	 * Everything-cubic step 17: random ticks for every cube that is entity ticking by its own level, not by its column's.
	 * Target: the patched {@code ServerLevel#isCubeRandomTicking}, asked by {@code tickChunk} for each cube in memory of a
	 * ticking column, lowest first (the column ticks while any of its cubes does).
	 */
	@ModifyReturnValue(method = "isCubeRandomTicking(J)Z", at = @At("RETURN"))
	private boolean deepworld$randomTicksPerCube(boolean ticking, long cubeKey) {
		return ticking && CubeQueries.randomTicks((ServerLevel) (Object) this, cubeKey);
	}

	/**
	 * Goal 3 step 8e, everything-cubic step 17: snow and ice only where the X/Z's top cube (by its surface index) is
	 * entity ticking, whichever cube at the X/Z made it tick. Target: {@code ServerLevel#tickPrecipitation}, called
	 * from {@code tickChunk}; cancelled after vanilla's draw, so the random sequence stays vanilla's.
	 */
	@Inject(method = "tickPrecipitation(Lnet/minecraft/core/BlockPos;)V", at = @At("HEAD"), cancellable = true)
	private void deepworld$precipitationOnTickingCube(BlockPos pos, CallbackInfo ci) {
		ServerLevel self = (ServerLevel) (Object) this;
		// everything-cubic step 15 (Q4): the heightmap is the X/Z's surface index, held while any cube there is in memory, so
		// the top may lie in a cube that is only stored (a roof): then nothing falls here.
		BlockPos top = self.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, pos);
		if (!CubeQueries.simulates(self, top.getX(), top.getY(), top.getZ(), CubeTickets.ENTITY_TICKING)) {
			ci.cancel();
		}
	}

	/**
	 * Everything-cubic step 17: lightning strikes only where the target's cube is entity ticking. The target is the top
	 * of the X/Z by its surface index (or a lightning rod, or a living entity near it: {@code findLightningTargetAround},
	 * whose heightmap is the index, everything-cubic step 15). Target: the {@code isRainingAt} check
	 * in {@code ServerLevel#tickThunder}, after the target is drawn, so the random sequence stays vanilla's.
	 */
	@WrapOperation(method = "tickThunder(Lnet/minecraft/world/level/chunk/LevelChunk;)V", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/server/level/ServerLevel;isRainingAt(Lnet/minecraft/core/BlockPos;)Z"))
	private boolean deepworld$lightningOnTickingCube(ServerLevel level, BlockPos pos, Operation<Boolean> original) {
		return CubeQueries.simulates(level, pos.getX(), pos.getY(), pos.getZ(), CubeTickets.ENTITY_TICKING) && original.call(level, pos);
	}

	/**
	 * Step 1.4: the scheduled ticks of a cube run when its column has its entities and the cube block-ticks (by its own
	 * level). {@code LevelTicks} keeps a container per cube and asks per cube, so a
	 * tick in a cube that does not tick waits in its container, in its order. Target: the patched
	 * {@code ServerLevel#isCubeTickingWithEntitiesLoaded}.
	 */
	@ModifyReturnValue(method = "isCubeTickingWithEntitiesLoaded(J)Z", at = @At("RETURN"))
	private boolean deepworld$ticksPerCube(boolean ticking, long cubeKey) {
		return CubeQueries.cubeTicks((ServerLevel) (Object) this, cubeKey, ticking);
	}

	@WrapOperation(method = "lambda$tick$0(Lnet/minecraft/world/TickRateManager;Lnet/minecraft/util/profiling/ProfilerFiller;Lnet/minecraft/world/entity/Entity;)V", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/server/level/DistanceManager;inEntityTickingRange(J)Z"))
	private boolean deepworld$entityGate(DistanceManager manager, long chunkPos, Operation<Boolean> original,
			TickRateManager tickRateManager, ProfilerFiller profiler, Entity entity) {
		ServerLevel self = (ServerLevel) (Object) this;
		if (CubeQueries.hasCube(self, entity.getBlockY())) {
			// The cube alone decides, not its column (step 8f; everything-cubic step 6).
			return CubeQueries.simulates(self, entity.getBlockX(), entity.getBlockY(), entity.getBlockZ(), CubeTickets.ENTITY_TICKING);
		}
		return original.call(manager, chunkPos);
	}
}
