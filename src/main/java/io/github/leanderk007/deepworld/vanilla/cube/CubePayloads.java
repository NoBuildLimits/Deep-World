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

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.levelgen.Heightmap;

import io.github.leanderk007.deepworld.DeepWorld;

/**
 * What the server sends a client about cubes (Step 1.6, "Network"; everything-cubic step 19, Q8): vanilla's
 * column packet and its forget packet are not sent; an X/Z's 2D data goes in {@link Surface}, and each cube a
 * player sees goes in a payload of its own.
 *
 * <ul>
 *   <li>{@link Surface}, {@code deepworld:surface}: an X/Z's 2D data, when the player's view first holds a
 *       cube there (the client's view of the X/Z starts with it), and again when it changed: the heightmap
 *       tops the client uses and the sky light sources, per x/z the lowest Y that sees the sky (Goal 4,
 *       "Daylight"). A client cannot work the sources out from the cubes it holds: what shades a position
 *       may lie in a cube far above its view.
 *   <li>{@link Forget}, {@code deepworld:cube_forget}: the player's view holds no cube at an X/Z any more;
 *       the client forgets the cubes it holds there and the X/Z's 2D data.
 *   <li>{@link Cube}, {@code deepworld:cube}: one cube's blocks and biomes (a section's network
 *       form), its block entities and its light.
 *   <li>{@link Light}, {@code deepworld:cube_light}: one cube's light, when it changed; also the sky
 *       light of the lowest cube above the player's view that holds any (Goal 4, "Daylight"): the
 *       light below it, down to the next cube that holds light, is its lowest layer's.
 *   <li>{@link View}, {@code deepworld:cube_view}: the cube the player's view is centred on and the
 *       view distance; the client forgets the cubes outside it ({@code core.network.CubeView}). One
 *       payload for a vertical move, not a forget for every X/Z in view.
 * </ul>
 *
 * <p>All are play-phase, server to client. The records are immutable once built and their arrays are
 * never shared with the game's own (a memory connection hands the same object to the client thread).
 */
public final class CubePayloads {

	/** One light layer of a cube is not part of the payload: the client keeps what it has. */
	public static final byte LIGHT_ABSENT = 0;
	/** One light layer of a cube is all zero. */
	public static final byte LIGHT_EMPTY = 1;
	/** One light layer of a cube follows as {@link #LIGHT_BYTES} bytes. */
	public static final byte LIGHT_DATA = 2;
	/** The server holds no layer of this kind for the cube any more: the client lets its own go. */
	public static final byte LIGHT_REMOVED = 3;
	/** The size of a light layer's nibble array. */
	public static final int LIGHT_BYTES = 2048;
	/** No section of the game is larger on the network; a longer one is refused while decoding. */
	private static final int MAX_SECTION_BYTES = 1 << 21;
	private static final int MAX_BLOCK_ENTITIES = 4096;

	private CubePayloads() {
	}

	/** Registers the payload types; once, on both sides, before any connection. */
	public static void register() {
		PayloadTypeRegistry.clientboundPlay().register(Cube.TYPE, Cube.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(Light.TYPE, Light.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(View.TYPE, View.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(Surface.TYPE, Surface.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(Forget.TYPE, Forget.CODEC);
	}

	/**
	 * A cube's light: per layer a state ({@link #LIGHT_ABSENT}, {@link #LIGHT_EMPTY}, {@link #LIGHT_DATA},
	 * {@link #LIGHT_REMOVED}) and, for {@link #LIGHT_DATA}, the layer's {@link #LIGHT_BYTES} bytes (otherwise an
	 * empty array). The client holds a layer exactly where the server said it holds one ({@code LIGHT_EMPTY} or
	 * {@code LIGHT_DATA}).
	 */
	public record LightData(byte skyState, byte[] sky, byte blockState, byte[] block) {

		public boolean isNone() {
			return skyState == LIGHT_ABSENT && blockState == LIGHT_ABSENT;
		}

		static void write(RegistryFriendlyByteBuf buf, LightData light) {
			writeLayer(buf, light.skyState, light.sky);
			writeLayer(buf, light.blockState, light.block);
		}

		static LightData read(RegistryFriendlyByteBuf buf) {
			byte skyState = buf.readByte();
			byte[] sky = readLayer(buf, skyState);
			byte blockState = buf.readByte();
			byte[] block = readLayer(buf, blockState);
			return new LightData(skyState, sky, blockState, block);
		}

		private static void writeLayer(RegistryFriendlyByteBuf buf, byte state, byte[] data) {
			buf.writeByte(state);
			if (state == LIGHT_DATA) {
				if (data.length != LIGHT_BYTES) {
					throw new IllegalArgumentException("a light layer of " + data.length + " bytes");
				}
				buf.writeBytes(data);
			}
		}

		private static byte[] readLayer(RegistryFriendlyByteBuf buf, byte state) {
			if (state == LIGHT_DATA) {
				byte[] data = new byte[LIGHT_BYTES];
				buf.readBytes(data);
				return data;
			}
			if (state != LIGHT_ABSENT && state != LIGHT_EMPTY && state != LIGHT_REMOVED) {
				throw new IllegalArgumentException("unknown light layer state " + state);
			}
			return new byte[0];
		}
	}

	/** One block entity of a cube, as vanilla's chunk packet describes one. */
	public record BlockEntityData(BlockPos pos, BlockEntityType<?> type, Optional<CompoundTag> tag) {

		static final StreamCodec<RegistryFriendlyByteBuf, BlockEntityData> CODEC = StreamCodec.composite(
				BlockPos.STREAM_CODEC, BlockEntityData::pos,
				ByteBufCodecs.registry(Registries.BLOCK_ENTITY_TYPE), BlockEntityData::type,
				ByteBufCodecs.OPTIONAL_COMPOUND_TAG, BlockEntityData::tag,
				BlockEntityData::new);
	}

	/**
	 * One cube.
	 *
	 * @param sectionY      the cube's section Y, a {@code long} as every cube Y in DeepWorld
	 * @param hasSection    whether {@code section} holds the cube's blocks and biomes; {@code false} for a
	 *                      cube that holds none but has light (a neighbour of a lit cube)
	 * @param section       the cube in a section's network form ({@code LevelChunkSection#write})
	 * @param blockEntities the cube's block entities
	 * @param light         the cube's light
	 */
	public record Cube(long chunkX, long sectionY, long chunkZ, boolean hasSection, byte[] section, List<BlockEntityData> blockEntities, LightData light)
			implements CustomPacketPayload {

		public static final Type<Cube> TYPE = new Type<>(DeepWorld.id("cube"));

		public static final StreamCodec<RegistryFriendlyByteBuf, Cube> CODEC = StreamCodec.of(Cube::write, Cube::read);

		private static void write(RegistryFriendlyByteBuf buf, Cube cube) {
			FriendlyByteBuf.writeCoordinate(buf, cube.chunkX);
			buf.writeLong(cube.sectionY);
			FriendlyByteBuf.writeCoordinate(buf, cube.chunkZ);
			buf.writeBoolean(cube.hasSection);
			if (cube.hasSection) {
				buf.writeByteArray(cube.section);
				buf.writeVarInt(cube.blockEntities.size());
				for (BlockEntityData blockEntity : cube.blockEntities) {
					BlockEntityData.CODEC.encode(buf, blockEntity);
				}
			}
			LightData.write(buf, cube.light);
		}

		private static Cube read(RegistryFriendlyByteBuf buf) {
			long chunkX = FriendlyByteBuf.readCoordinate(buf);
			long sectionY = buf.readLong();
			long chunkZ = FriendlyByteBuf.readCoordinate(buf);
			boolean hasSection = buf.readBoolean();
			byte[] section = new byte[0];
			List<BlockEntityData> blockEntities = List.of();
			if (hasSection) {
				section = buf.readByteArray(MAX_SECTION_BYTES);
				int count = buf.readVarInt();
				if (count < 0 || count > MAX_BLOCK_ENTITIES) {
					throw new IllegalArgumentException(count + " block entities in one cube");
				}
				blockEntities = new ArrayList<>(count);
				for (int i = 0; i < count; i++) {
					blockEntities.add(BlockEntityData.CODEC.decode(buf));
				}
			}
			return new Cube(chunkX, sectionY, chunkZ, hasSection, section, blockEntities, LightData.read(buf));
		}

		@Override
		public Type<Cube> type() {
			return TYPE;
		}
	}

	/** The light of one cube that changed. */
	public record Light(long chunkX, long sectionY, long chunkZ, LightData light) implements CustomPacketPayload {

		public static final Type<Light> TYPE = new Type<>(DeepWorld.id("cube_light"));

		public static final StreamCodec<RegistryFriendlyByteBuf, Light> CODEC = StreamCodec.of((buf, light) -> {
			FriendlyByteBuf.writeCoordinate(buf, light.chunkX);
			buf.writeLong(light.sectionY);
			FriendlyByteBuf.writeCoordinate(buf, light.chunkZ);
			LightData.write(buf, light.light);
		}, buf -> new Light(FriendlyByteBuf.readCoordinate(buf), buf.readLong(), FriendlyByteBuf.readCoordinate(buf), LightData.read(buf)));

		@Override
		public Type<Light> type() {
			return TYPE;
		}
	}

	/** The player's view of cubes: centred on cube {@code centreY}, at {@code verticalDistance} up and down. */
	public record View(long centreY, int verticalDistance) implements CustomPacketPayload {

		public static final Type<View> TYPE = new Type<>(DeepWorld.id("cube_view"));

		public static final StreamCodec<RegistryFriendlyByteBuf, View> CODEC = StreamCodec.of((buf, view) -> {
			buf.writeLong(view.centreY);
			buf.writeVarInt(view.verticalDistance);
		}, buf -> new View(buf.readLong(), buf.readVarInt()));

		@Override
		public Type<View> type() {
			return TYPE;
		}
	}

	/**
	 * An X/Z's 2D data (Q8).
	 *
	 * @param heightmaps     the heightmap kinds the client uses ({@code Heightmap.Types#sendToClient}), each in the form
	 *                       {@code Heightmap#getRawData} gives and {@code ChunkAccess#setHeightmap} takes
	 * @param lowestSourceYs 256 values (x + z * 16), each the lowest Y of that x/z that sees the sky
	 */
	public record Surface(long chunkX, long chunkZ, Map<Heightmap.Types, long[]> heightmaps, long[] lowestSourceYs) implements CustomPacketPayload {

		public static final Type<Surface> TYPE = new Type<>(DeepWorld.id("surface"));

		/** More longs than any heightmap's packed form holds (vanilla's 256 tops of up to 64 bits, or the wide form). */
		private static final int MAX_HEIGHTMAP_LONGS = 258;

		public static final StreamCodec<RegistryFriendlyByteBuf, Surface> CODEC = StreamCodec.of(Surface::write, Surface::read);

		private static void write(RegistryFriendlyByteBuf buf, Surface surface) {
			if (surface.lowestSourceYs.length != 256) {
				throw new IllegalArgumentException(surface.lowestSourceYs.length + " sky light sources for an X/Z");
			}
			FriendlyByteBuf.writeCoordinate(buf, surface.chunkX);
			FriendlyByteBuf.writeCoordinate(buf, surface.chunkZ);
			buf.writeVarInt(surface.heightmaps.size());
			for (Map.Entry<Heightmap.Types, long[]> entry : surface.heightmaps.entrySet()) {
				Heightmap.Types.STREAM_CODEC.encode(buf, entry.getKey());
				buf.writeLongArray(entry.getValue());
			}
			for (long y : surface.lowestSourceYs) {
				FriendlyByteBuf.writeCoordinate(buf, y);
			}
		}

		private static Surface read(RegistryFriendlyByteBuf buf) {
			long chunkX = FriendlyByteBuf.readCoordinate(buf);
			long chunkZ = FriendlyByteBuf.readCoordinate(buf);
			int kinds = buf.readVarInt();
			if (kinds < 0 || kinds > Heightmap.Types.values().length) {
				throw new IllegalArgumentException(kinds + " heightmaps for an X/Z");
			}
			Map<Heightmap.Types, long[]> heightmaps = new EnumMap<>(Heightmap.Types.class);
			for (int i = 0; i < kinds; i++) {
				Heightmap.Types type = Heightmap.Types.STREAM_CODEC.decode(buf);
				int length = buf.readVarInt();
				if (length < 0 || length > MAX_HEIGHTMAP_LONGS) {
					throw new IllegalArgumentException("a heightmap of " + length + " longs");
				}
				long[] data = new long[length];
				for (int j = 0; j < length; j++) {
					data[j] = buf.readLong();
				}
				heightmaps.put(type, data);
			}
			long[] ys = new long[256];
			for (int i = 0; i < ys.length; i++) {
				ys[i] = FriendlyByteBuf.readCoordinate(buf);
			}
			return new Surface(chunkX, chunkZ, heightmaps, ys);
		}

		@Override
		public Type<Surface> type() {
			return TYPE;
		}
	}

	/** The player's view holds no cube at this X/Z any more (Q8): the client forgets its cubes there and its 2D data. */
	public record Forget(long chunkX, long chunkZ) implements CustomPacketPayload {

		public static final Type<Forget> TYPE = new Type<>(DeepWorld.id("cube_forget"));

		public static final StreamCodec<RegistryFriendlyByteBuf, Forget> CODEC = StreamCodec.of((buf, forget) -> {
			FriendlyByteBuf.writeCoordinate(buf, forget.chunkX);
			FriendlyByteBuf.writeCoordinate(buf, forget.chunkZ);
		}, buf -> new Forget(FriendlyByteBuf.readCoordinate(buf), FriendlyByteBuf.readCoordinate(buf)));

		@Override
		public Type<Forget> type() {
			return TYPE;
		}
	}
}
