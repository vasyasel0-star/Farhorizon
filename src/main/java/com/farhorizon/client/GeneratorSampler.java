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
import net.minecraft.world.level.Level;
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
    private boolean end;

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
        GeneratorSampler gs = new GeneratorSampler(cache.getGenerator(), cache.randomState(), sl);
        gs.end = clientLevel.dimension() == Level.END;
        return gs;
    }

    public boolean isEnd() {
        return end;
    }

    /** Per-thread direct-mapped cache of lattice samples (neighbouring cells share lattice points). */
    public static final class Cache {
        final long[] keys = new long[1 << 15], vals = new long[1 << 15];

        public Cache() {
            java.util.Arrays.fill(keys, Long.MIN_VALUE);
        }
    }

    private long lattice(Cache c, int li, long i, long j, int step) {
        long key = ((i & 0x3FFFFFFL) << 36) | ((j & 0x3FFFFFFL) << 10) | li;
        int h = (int) ((key * -7046029254386353131L) >>> 49);
        if (c.keys[h] == key) return c.vals[h];
        long v = sample((int) (i * step), (int) (j * step));
        c.keys[h] = key;
        c.vals[h] = v;
        return v;
    }

    /**
     * Approximate cell value from a sparse lattice with bilinear height: terrain noise is smooth at 4 blocks anyway, so
     * cells under 4 blocks use a 4-block lattice, far cells (8+ blocks) use a lattice of twice the cell size.
     * Costs 1/16 .. 1/4 of the generator calls of sampling every cell. The End keeps exact sampling (small islands).
     */
    public long sampleCell(int x0, int z0, int cell, int sub, int li, Cache c) {
        int step = li <= 1 ? 4 : li >= 3 ? cell * 2 : 0;
        if (end || step == 0) return sample(x0, z0, cell, sub);
        double u = (x0 + cell * 0.5) / step, w = (z0 + cell * 0.5) / step;
        long i = (long) Math.floor(u), j = (long) Math.floor(w);
        double fx = u - i, fz = w - j;
        long a = lattice(c, li, i, j, step), b = lattice(c, li, i + 1, j, step);
        long d = lattice(c, li, i, j + 1, step), e = lattice(c, li, i + 1, j + 1, step);
        long near = fz < 0.5 ? (fx < 0.5 ? a : b) : (fx < 0.5 ? d : e);
        if (near == 0L) return 0L;
        if (a == 0L || b == 0L || d == 0L || e == 0L) return near;
        double h0 = ColumnStore.height(a) * (1 - fx) + ColumnStore.height(b) * fx;
        double h1 = ColumnStore.height(d) * (1 - fx) + ColumnStore.height(e) * fx;
        int hh = (int) Math.round(h0 * (1 - fz) + h1 * fz);
        return ColumnStore.pack(ColumnStore.rgb(near), ColumnStore.side(near), hh, ColumnStore.water(near));
    }

    /**
     * Samples a cell whose corner is (x0, z0) and which is `cell` blocks wide. With sub > 1 the highest of sub x sub
     * points wins, so small floating islands are not lost in coarse cells.
     */
    public long sample(int x0, int z0, int cell, int sub) {
        if (sub <= 1) return sample(x0 + cell / 2, z0 + cell / 2);
        long best = 0L;
        int bestH = Integer.MIN_VALUE;
        for (int i = 0; i < sub; i++) {
            for (int j = 0; j < sub; j++) {
                long v = sample(x0 + (int) ((i + 0.5) * cell / sub), z0 + (int) ((j + 0.5) * cell / sub));
                if (v != 0L && ColumnStore.height(v) > bestH) {
                    best = v;
                    bestH = ColumnStore.height(v);
                }
            }
        }
        return best;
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
