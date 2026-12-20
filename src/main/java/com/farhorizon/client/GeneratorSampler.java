package com.farhorizon.client;

import com.farhorizon.data.ColumnStore;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * Singleplayer only: asks the integrated server's chunk generator for the approximate surface height and biome
 * WITHOUT generating chunks (noise only). Safe to call from the worker thread.
 */
public final class GeneratorSampler {
    private final ChunkGenerator gen;
    private final RandomState randomState;
    private final LevelHeightAccessor access;
    private final int seaLevel;

    private GeneratorSampler(ChunkGenerator gen, RandomState rs, LevelHeightAccessor access) {
        this.gen = gen;
        this.randomState = rs;
        this.access = access;
        this.seaLevel = gen.getSeaLevel();
    }

    public static GeneratorSampler create(ClientLevel clientLevel) {
        MinecraftServer server = Minecraft.getInstance().getSingleplayerServer();
        if (server == null) return null;
        ServerLevel sl = server.getLevel(clientLevel.dimension());
        if (sl == null) return null;
        ServerChunkCache cache = sl.getChunkSource();
        return new GeneratorSampler(cache.getGenerator(), cache.randomState(), sl);
    }

    /** @return packed ColumnStore value or 0 when there is nothing to draw (void). */
    public long sample(int x, int z) {
        int top = gen.getBaseHeight(x, z, Heightmap.Types.WORLD_SURFACE_WG, access, randomState);
        if (top <= access.getMinBuildHeight() + 1) return 0L;

        Holder<Biome> holder = gen.getBiomeSource().getNoiseBiome(
                QuartPos.fromBlock(x), QuartPos.fromBlock(top), QuartPos.fromBlock(z), randomState.sampler());
        Biome biome = holder.value();
        float temp = biome.getBaseTemperature();

        int rgb;
        int water = 0;
        if (top <= seaLevel && (holder.is(BiomeTags.IS_OCEAN) || holder.is(BiomeTags.IS_RIVER))) {
            rgb = biome.getWaterColor();
            water = holder.is(Biomes.DEEP_OCEAN) || holder.is(Biomes.DEEP_COLD_OCEAN) || holder.is(Biomes.DEEP_FROZEN_OCEAN)
                    || holder.is(Biomes.DEEP_LUKEWARM_OCEAN) ? 40 : 12; // darker where deep
        } else if (holder.is(BiomeTags.IS_END)) {
            rgb = 0xDBDE9E; // end stone
        } else if (top > 200 || temp < 0.15f) {
            rgb = 0xF0F4F8; // snow
        } else if (holder.is(BiomeTags.IS_BEACH)) {
            rgb = 0xDBD0A0; // sand
        } else if (holder.is(Biomes.DESERT)) {
            rgb = 0xDECB94;
        } else if (holder.is(BiomeTags.IS_BADLANDS)) {
            rgb = 0xA9582F;
        } else if (holder.is(BiomeTags.IS_MOUNTAIN) && top > 110) {
            rgb = 0x808080; // bare rock
        } else {
            rgb = biome.getGrassColor(x, z);
        }
        return ColumnStore.pack(rgb & 0xFFFFFF, rgb & 0xFFFFFF, top, water);
    }
}
