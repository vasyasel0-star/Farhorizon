package com.farhorizon.client;

import com.farhorizon.FarConfig;
import com.farhorizon.FarHorizon;
import com.farhorizon.data.ColumnStore;

/**
 * Singleplayer: fills the LOD around the player from the WORLD GENERATOR (noise only, no chunks are loaded or generated).
 * This is what makes LOD appear in a brand-new world, or far outside the explored area, without flying there.
 * The values are marked approximate; real data (loaded chunks, saved chunks) always replaces them.
 * Works level by level in square rings, nearest first, and only fills cells that are still unknown.
 */
public final class LodGenerator extends Thread {
    private final GeneratorSampler g;
    private final ColumnStore store;
    private final TerrainWorker worker;
    private final ColumnStore.Reader rd;
    private final int levels, maxH;
    private final int[] ring;       // packed (dx+512, dz+512), sorted by chebyshev ring
    private final int[] ringStart;  // first index of every ring
    private final int[] cursor, segEnd, segStart, lastH, lastI, anchorCx, anchorCz;
    private final double[] anchorX, anchorZ;
    private final boolean[] complete;
    private volatile boolean stop;

    public LodGenerator(GeneratorSampler g, ColumnStore store, TerrainWorker worker, int levels, int res) {
        super("FarHorizon-LodGen");
        setDaemon(true);
        setPriority(Thread.MIN_PRIORITY);
        this.g = g;
        this.store = store;
        this.worker = worker;
        this.rd = store.reader();
        this.levels = levels;
        this.maxH = res / 2 - 4;

        int n = (2 * maxH + 1) * (2 * maxH + 1);
        ring = new int[n];
        ringStart = new int[maxH + 2];
        int k = 0;
        for (int r = 0; r <= maxH; r++) {
            ringStart[r] = k;
            if (r == 0) {
                ring[k++] = (512 << 16) | 512;
                continue;
            }
            for (int i = -r; i <= r; i++) {
                ring[k++] = ((i + 512) << 16) | (-r + 512);
                ring[k++] = ((i + 512) << 16) | (r + 512);
            }
            for (int i = -r + 1; i <= r - 1; i++) {
                ring[k++] = ((-r + 512) << 16) | (i + 512);
                ring[k++] = ((r + 512) << 16) | (i + 512);
            }
        }
        ringStart[maxH + 1] = k;

        cursor = new int[levels];
        segEnd = new int[levels];
        segStart = new int[levels];
        lastH = new int[levels];
        lastI = new int[levels];
        anchorCx = new int[levels];
        anchorCz = new int[levels];
        anchorX = new double[levels];
        anchorZ = new double[levels];
        complete = new boolean[levels];
        java.util.Arrays.fill(lastH, -1);
    }

    public void shutdown() {
        stop = true;
        interrupt();
    }

    /** Decides which cells of a level to cover and restarts the level when the plan or the player position changed. */
    private void plan(int li) {
        long cell = 1L << li;
        float outer = li >= levels - 1 ? FarConfig.farDistance * 16f : FarConfig.lodOuter(li, levels, 2 * (maxH + 4));
        int h = (int) Math.min(maxH, Math.ceil(outer / cell) + 24);
        // what the finer band and real chunks already cover is not needed
        float inner = Math.max(li == 0 ? 0f : FarConfig.lodOuter(li - 1, levels, 2 * (maxH + 4)), FarPreload.vanillaRadiusBlocks);
        int in = Math.max(0, (int) (inner / cell) - 2);
        double cx = worker.camX, cz = worker.camZ;
        boolean moved = Math.abs(cx - anchorX[li]) > 16 || Math.abs(cz - anchorZ[li]) > 16;
        if (h != lastH[li] || in != lastI[li] || moved) {
            lastH[li] = h;
            lastI[li] = in;
            anchorX[li] = cx;
            anchorZ[li] = cz;
            anchorCx[li] = (int) Math.floorDiv((long) Math.floor(cx), cell);
            anchorCz[li] = (int) Math.floorDiv((long) Math.floor(cz), cell);
            segStart[li] = ringStart[Math.min(in, maxH + 1)];
            segEnd[li] = in > h ? segStart[li] : ringStart[h + 1];
            cursor[li] = segStart[li];
            complete[li] = segEnd[li] <= segStart[li];
        }
    }

    /** @return samples taken */
    private int step(int li, int maxSamples) {
        long cell = 1L << li;
        int sampled = 0;
        int p = cursor[li];
        int end = segEnd[li];
        while (p < end && sampled < maxSamples) {
            int o = ring[p++];
            int cx = anchorCx[li] + ((o >>> 16) - 512), cz = anchorCz[li] + ((o & 0xFFFF) - 512);
            if (rd.get(li, cx, cz) != 0L) continue;
            sampled++;
            try {
                long v = g.sample((int) (cx * cell + cell / 2), (int) (cz * cell + cell / 2));
                if (v != 0L && store.putIfUnknown(li, cx, cz, v | ColumnStore.APPROX)) worker.invalidateCell(li, cx, cz);
            } catch (Throwable t) {
                // a modded generator may refuse a column; just skip it
            }
        }
        cursor[li] = p;
        if (p >= end) complete[li] = true;
        return sampled;
    }

    @Override
    public void run() {
        while (!stop) {
            try {
                if (!FarConfig.enabled || !FarConfig.generateFromSeed) {
                    Thread.sleep(500);
                    continue;
                }
                if (worker.pending.get() > 30_000) {
                    Thread.sleep(40);
                    continue;
                }
                boolean turbo = FarPreload.turbo;
                long deadline = System.nanoTime() + (turbo ? 45_000_000L : 5_000_000L);
                for (int li = 0; li < levels; li++) plan(li);

                boolean allDone;
                do {
                    allDone = true;
                    for (int li = 0; li < levels; li++) {
                        if (complete[li]) continue;
                        step(li, turbo ? 64 : 16);
                        if (!complete[li]) allDone = false;
                    }
                } while (!allDone && System.nanoTime() < deadline);

                long total = 0, done = 0;
                for (int li = 0; li < levels; li++) {
                    total += Math.max(0, segEnd[li] - segStart[li]);
                    done += Math.max(0, cursor[li] - segStart[li]);
                }
                FarPreload.genProgress = total == 0 ? 1f : (float) ((double) done / total);
                FarPreload.genDone = allDone;
                Thread.sleep(turbo ? 3 : 60);
            } catch (InterruptedException e) {
                break;
            } catch (Throwable t) {
                FarHorizon.LOGGER.error("Far Horizon LOD generator error", t);
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }
    }
}
