package com.farhorizon.client;

import com.farhorizon.FarConfig;
import com.farhorizon.FarHorizon;
import com.farhorizon.data.ColumnStore;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Singleplayer: fills the LOD around the player from the WORLD GENERATOR (noise only, no chunks are loaded or generated).
 * Several worker threads claim small batches of ring cells from a shared plan, so the whole view fills in seconds.
 * Cells with nothing to draw (void) are remembered as VOID, so they are never sampled twice (also saved to the disk cache).
 * Values are marked approximate; real data (loaded chunks, saved chunks) always replaces them.
 */
public final class LodGenerator extends Thread {
    private static final int BATCH = 96;

    private static final class Plan {
        final int h, in, anchorCx, anchorCz, start, end;
        final double ax, az;
        final AtomicInteger cursor;
        final AtomicInteger finished = new AtomicInteger();

        Plan(int h, int in, int anchorCx, int anchorCz, int start, int end, double ax, double az) {
            this.h = h;
            this.in = in;
            this.anchorCx = anchorCx;
            this.anchorCz = anchorCz;
            this.start = start;
            this.end = end;
            this.ax = ax;
            this.az = az;
            this.cursor = new AtomicInteger(start);
        }
    }

    private final GeneratorSampler g;
    private final ColumnStore store;
    private final TerrainWorker worker;
    private final int levels, maxH;
    private final int[] ring;       // packed (dx+512, dz+512), sorted by chebyshev ring
    private final int[] ringStart;  // first index of every ring
    private final AtomicReferenceArray<Plan> plans;
    private volatile Thread[] pool = new Thread[0];
    private volatile boolean stop;

    public LodGenerator(GeneratorSampler g, ColumnStore store, TerrainWorker worker, int levels, int res) {
        super("FarHorizon-LodGen");
        setDaemon(true);
        setPriority(Thread.MIN_PRIORITY);
        this.g = g;
        this.store = store;
        this.worker = worker;
        this.levels = levels;
        this.maxH = res / 2 - 4;
        this.plans = new AtomicReferenceArray<>(levels);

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
    }

    public void shutdown() {
        stop = true;
        interrupt();
        for (Thread t : pool) t.interrupt();
    }

    private static int threadCount() {
        if (FarConfig.lodThreads > 0) return Math.min(12, FarConfig.lodThreads);
        int cores = Runtime.getRuntime().availableProcessors();
        return Math.max(2, Math.min(6, cores / 2));
    }

    /** Decides which cells of a level to cover and replaces the plan when it or the player position changed. */
    private void plan(int li) {
        long cell = 1L << li;
        float outer = li >= levels - 1 ? FarConfig.farDistance * 16f : FarConfig.lodOuter(li, levels, 2 * (maxH + 4));
        int h = (int) Math.min(maxH, Math.ceil(outer / cell) + 24);
        // what the finer band and real chunks already cover is not needed
        float inner = Math.max(li == 0 ? 0f : FarConfig.lodOuter(li - 1, levels, 2 * (maxH + 4)), FarPreload.vanillaRadiusBlocks);
        int in = Math.max(0, (int) (inner / cell) - 2);
        double cx = worker.camX, cz = worker.camZ;
        Plan old = plans.get(li);
        boolean moved = old == null || Math.abs(cx - old.ax) > 16 || Math.abs(cz - old.az) > 16;
        if (old != null && old.h == h && old.in == in && !moved) return;
        int start = ringStart[Math.min(in, maxH + 1)];
        int end = in > h ? start : ringStart[h + 1];
        plans.set(li, new Plan(h, in,
                (int) Math.floorDiv((long) Math.floor(cx), cell), (int) Math.floorDiv((long) Math.floor(cz), cell),
                start, end, cx, cz));
    }

    private void process(ColumnStore.Reader rd, int li, Plan p, int s, int e) {
        long cell = 1L << li;
        int sub = g.isEnd() ? (li >= 5 ? 3 : li >= 2 ? 2 : 1) : 1; // End islands are small: take several samples per coarse cell
        rd.reset();
        for (int i = s; i < e; i++) {
            int o = ring[i];
            int cx = p.anchorCx + ((o >>> 16) - 512), cz = p.anchorCz + ((o & 0xFFFF) - 512);
            if (rd.get(li, cx, cz) != 0L) continue;
            try {
                long v = g.sample((int) (cx * cell), (int) (cz * cell), (int) cell, sub);
                long w = v != 0L ? (v | ColumnStore.APPROX) : ColumnStore.VOID;
                if (store.putIfUnknown(li, cx, cz, w) && v != 0L) worker.invalidateCell(li, cx, cz);
            } catch (Throwable t) {
                // a modded generator may refuse a column; just skip it
            }
        }
    }

    private void workLoop(int id) {
        ColumnStore.Reader rd = store.reader();
        int rot = id;
        while (!stop) {
            try {
                if (!FarConfig.enabled || !FarConfig.generateFromSeed) {
                    Thread.sleep(500);
                    continue;
                }
                if (worker.pending.get() > 80_000) {
                    Thread.sleep(20);
                    continue;
                }
                boolean did = false;
                for (int k = 0; k < levels; k++) {
                    int li = (rot + k) % levels;
                    Plan p = plans.get(li);
                    if (p == null) continue;
                    int s = p.cursor.getAndAdd(BATCH);
                    if (s >= p.end) continue;
                    int e = Math.min(s + BATCH, p.end);
                    process(rd, li, p, s, e);
                    p.finished.addAndGet(e - s);
                    rot = li + 1;
                    did = true;
                    break;
                }
                if (!did) Thread.sleep(60);
            } catch (InterruptedException e) {
                break;
            } catch (Throwable t) {
                FarHorizon.LOGGER.error("Far Horizon LOD generator worker error", t);
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }
    }

    @Override
    public void run() {
        int n = threadCount();
        Thread[] ws = new Thread[n];
        for (int i = 0; i < n; i++) {
            final int id = i;
            ws[i] = new Thread(() -> workLoop(id), "FarHorizon-LodGen-" + i);
            ws[i].setDaemon(true);
            ws[i].setPriority(Thread.MIN_PRIORITY);
            ws[i].start();
        }
        pool = ws;
        if (stop) for (Thread t : ws) t.interrupt();
        while (!stop) {
            try {
                if (!FarConfig.enabled || !FarConfig.generateFromSeed) {
                    Thread.sleep(500);
                    continue;
                }
                for (int li = 0; li < levels; li++) plan(li);
                long total = 0, done = 0;
                boolean allDone = true;
                for (int li = 0; li < levels; li++) {
                    Plan p = plans.get(li);
                    if (p == null) continue;
                    int tot = p.end - p.start, f = Math.min(tot, p.finished.get());
                    total += tot;
                    done += f;
                    if (f < tot) allDone = false;
                }
                FarPreload.genProgress = total == 0 ? 1f : (float) ((double) done / total);
                FarPreload.genDone = allDone;
                Thread.sleep(FarPreload.turbo ? 40 : 100);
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
        for (Thread t : ws) t.interrupt();
    }
}
