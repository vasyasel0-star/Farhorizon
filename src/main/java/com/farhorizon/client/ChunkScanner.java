package com.farhorizon.client;

import com.farhorizon.data.ColumnStore;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;

/** Reads every column (1 block resolution) of a loaded client chunk into all LOD levels of the store. */
public final class ChunkScanner {
    private ChunkScanner() {}

    public static void scan(ClientLevel level, LevelChunk chunk, ColumnStore store, TerrainWorker worker, int levelCount) {
        ChunkPos cp = chunk.getPos();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        BlockSource src = new BlockSource() {
            @Override
            public BlockState get(int x, int y, int z) {
                return chunk.getBlockState(pos.set(x, y, z));
            }

            @Override
            public Biome biome(int x, int y, int z) {
                return level.getBiome(pos.set(x, y, z)).value();
            }
        };
        int minY = level.getMinBuildHeight();
        int maxY = level.getMaxBuildHeight() - 1;
        long[] cols = new long[256];
        boolean any = false;
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, lx, lz);
                long v = ColumnSampler.sample(src, cp.getMinBlockX() + lx, cp.getMinBlockZ() + lz, Math.min(top, maxY), minY);
                cols[lz * 16 + lx] = v;
                if (v != 0L) any = true;
            }
        }
        if (!any) return;
        if (LodWriter.writeChunk(store, cp.x, cp.z, cols, 0, levelCount - 1)) worker.invalidateChunk(cp.x, cp.z);
    }
}
