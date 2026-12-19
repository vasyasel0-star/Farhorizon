package com.farhorizon.client;

import com.farhorizon.data.ColumnStore;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/** Turns one vertical column of blocks into a packed ColumnStore entry (top color, wall color, height, water depth). */
public final class ColumnSampler {
    private ColumnSampler() {}

    /** Things you can walk through (grass, flowers, torches...) are skipped so the ground below is shown. */
    static boolean passable(BlockState s) {
        if (s.isAir()) return true;
        if (!s.getFluidState().isEmpty() || s.is(Blocks.SNOW)) return false;
        return s.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty();
    }

    private static boolean isWater(BlockState s) {
        return s.getFluidState().is(FluidTags.WATER);
    }

    /** @return packed column, or 0 when nothing solid was found between startY and minY. */
    public static long sample(BlockSource src, int x, int z, int startY, int minY) {
        int y = startY;
        BlockState st = null;
        for (; y >= minY; y--) {
            BlockState s = src.get(x, y, z);
            if (!passable(s)) {
                st = s;
                break;
            }
        }
        if (st == null) return 0L;
        Biome biome = src.biome(x, y, z);

        if (isWater(st)) {
            int depth = 0;
            for (int yy = y; yy >= minY && depth < 255; yy--) {
                if (!isWater(src.get(x, yy, z))) break;
                depth++;
            }
            int rgb = biome.getWaterColor() & 0xFFFFFF;
            return ColumnStore.pack(rgb, rgb, y + 1, depth);
        }
        if (st.is(Blocks.LAVA)) {
            return ColumnStore.pack(0xE0601A, 0xE0601A, y + 1, 0);
        }

        int top = LodColors.top(st, biome, x, z);
        BlockState sideState = null;
        for (int k = 2; k >= 1 && sideState == null; k--) {
            if (y - k < minY) continue;
            BlockState s = src.get(x, y - k, z);
            if (!passable(s) && !isWater(s)) sideState = s;
        }
        int side = LodColors.side(sideState != null ? sideState : st, biome, x, z);
        return ColumnStore.pack(top, side, y + 1, 0);
    }
}
