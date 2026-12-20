package com.farhorizon.client;

import com.farhorizon.data.ColumnStore;

/** Writes one chunk's 16x16 columns into every LOD level of the store (mip pyramid, 1 << level blocks per cell). */
public final class LodWriter {
    private LodWriter() {}

    /** True when the world generator fills the LOD: then one loaded chunk must not overwrite a cell much larger than itself. */
    public static volatile boolean preferGenerated;

    /** @return true if anything in the store changed. */
    public static boolean writeChunk(ColumnStore store, int cx, int cz, long[] cols, int minLevel, int maxLevel) {
        boolean changed = false;
        for (int lvl = minLevel; lvl <= maxLevel; lvl++) {
            long cell = 1L << lvl;
            if (cell <= 16) {
                int c = (int) cell, n = 16 / c;
                long baseX = Math.floorDiv(cx * 16L, cell), baseZ = Math.floorDiv(cz * 16L, cell);
                for (int tz = 0; tz < n; tz++) {
                    for (int tx = 0; tx < n; tx++) {
                        long v = merge(cols, tx * c, tz * c, c);
                        if (store.put(lvl, (int) (baseX + tx), (int) (baseZ + tz), v)) changed = true;
                    }
                }
            } else {
                // cells larger than a chunk: one chunk is a poor sample of the whole cell (it made fake plateaus/mountains),
                // so with a generator (average of several samples) the chunk does not write these levels at all
                if (preferGenerated) continue;
                // without a generator only the chunk that contains the cell center writes it
                long ccx = Math.floorDiv(cx * 16L, cell), ccz = Math.floorDiv(cz * 16L, cell);
                if (Math.floorDiv(ccx * cell + cell / 2, 16L) != cx || Math.floorDiv(ccz * cell + cell / 2, 16L) != cz) continue;
                long v = merge(cols, 0, 0, 16);
                if (store.put(lvl, (int) ccx, (int) ccz, v)) changed = true;
            }
        }
        return changed;
    }

    /** True if this chunk owns (writes) a cell at the given level. */
    public static boolean owns(int cx, int cz, int lvl) {
        long cell = 1L << lvl;
        if (cell <= 16) return true;
        if (preferGenerated) return false;
        long ccx = Math.floorDiv(cx * 16L, cell), ccz = Math.floorDiv(cz * 16L, cell);
        return Math.floorDiv(ccx * cell + cell / 2, 16L) == cx && Math.floorDiv(ccz * cell + cell / 2, 16L) == cz;
    }

    /** Average color, height halfway between mean and max (keeps buildings/trees readable), wall color of the tallest column. */
    private static long merge(long[] cols, int x0, int z0, int size) {
        int n = 0, sr = 0, sg = 0, sb = 0, sh = 0, sw = 0, maxH = Integer.MIN_VALUE;
        long tallest = 0L;
        for (int z = z0; z < z0 + size; z++) {
            for (int x = x0; x < x0 + size; x++) {
                long v = cols[z * 16 + x];
                if (v == 0L) continue;
                int rgb = ColumnStore.rgb(v);
                sr += (rgb >> 16) & 255;
                sg += (rgb >> 8) & 255;
                sb += rgb & 255;
                int h = ColumnStore.height(v);
                sh += h;
                sw += ColumnStore.water(v);
                if (h > maxH) {
                    maxH = h;
                    tallest = v;
                }
                n++;
            }
        }
        if (n == 0) return 0L;
        int rgb = ((sr / n) << 16) | ((sg / n) << 8) | (sb / n);
        int mean = Math.floorDiv(sh, n);
        // fine cells keep trees/buildings readable (halfway to the tallest column); from 8 blocks on use the plain mean,
        // otherwise hills and canopies pile up into exaggerated relief far away
        int h = size >= 8 ? mean : (mean + maxH + 1) >> 1;
        return ColumnStore.pack(rgb, ColumnStore.side(tallest), h, sw / n);
    }
}
