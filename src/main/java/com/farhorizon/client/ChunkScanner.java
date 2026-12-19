package com.farhorizon.client;

import com.farhorizon.data.ColumnStore;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.MapColor;

/** Reads the real top block color + height of loaded client chunks into the ColumnStore (16 samples per chunk). */
public final class ChunkScanner {
    private ChunkScanner() {}

    public static void scan(ClientLevel level, LevelChunk chunk, ColumnStore store, TerrainWorker worker) {
        ChunkPos cp = chunk.getPos();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int minY = level.getMinBuildHeight();
        boolean changed = false;

        for (int qx = 0; qx < 4; qx++) {
            for (int qz = 0; qz < 4; qz++) {
                int lx = qx * 4 + 2, lz = qz * 4 + 2;
                int x = cp.getMinBlockX() + lx, z = cp.getMinBlockZ() + lz;
                int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, lx, lz);
                int y = Math.min(top - 1, level.getMaxBuildHeight() - 1);
                int rgb = -1, h = 0;
                for (int steps = 0; y >= minY && steps < 32; y--, steps++) {
                    pos.set(x, y, z);
                    BlockState st = chunk.getBlockState(pos);
                    if (st.isAir()) continue;
                    MapColor mc = st.getMapColor(chunk, pos);
                    if (mc == MapColor.NONE) continue;
                    rgb = color(level, st, mc, pos, x, z);
                    h = y + 1;
                    break;
                }
                if (rgb < 0) continue;
                if (store.put(Math.floorDiv(x, 4), Math.floorDiv(z, 4), ColumnStore.pack(rgb, h))) changed = true;
            }
        }
        if (changed) worker.invalidateChunk(cp.x, cp.z);
    }

    private static int color(ClientLevel level, BlockState st, MapColor mc, BlockPos pos, int x, int z) {
        if (st.is(Blocks.GRASS_BLOCK)) {
            return level.getBiome(pos).value().getGrassColor(x, z) & 0xFFFFFF;
        }
        if (st.getFluidState().is(FluidTags.WATER)) {
            Biome b = level.getBiome(pos).value();
            return b.getWaterColor() & 0xFFFFFF;
        }
        if (st.is(BlockTags.LEAVES)) {
            return level.getBiome(pos).value().getFoliageColor() & 0xFFFFFF;
        }
        return mc.col & 0xFFFFFF;
    }
}
