package com.farhorizon.client;

import com.farhorizon.FarConfig;
import com.farhorizon.FarHorizon;
import com.farhorizon.data.ColumnStore;

import java.util.Arrays;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Background thread that keeps the toroidal clipmap textures filled. No GL calls here.
 *
 * Differences to the first version:
 *  - results travel in big primitive batches (no object per texel, far less GC and queue overhead);
 *  - a level is only scanned when its window moved (or a previous scan hit its budget), idle passes cost ~nothing;
 *  - chunk invalidations refresh the affected cells directly instead of forcing a full re-scan;
 *  - every texel carries a "wrap tag" (which torus lap it belongs to) in its blue channel, so the shader can tell
 *    stale data from a previous camera position apart from real data and never shows it.
 */
public final class TerrainWorker extends Thread {
    public static final float UNKNOWN = -100000f;
    public static final int BATCH = 4096;

    public static final class Batch {
        public final int[] lvl = new int[BATCH];
        public final int[] idx = new int[BATCH];
        public final float[] v = new float[BATCH * 4];
        public int n;
    }

    public final ConcurrentLinkedQueue<Batch> out = new ConcurrentLinkedQueue<>();
    /** Number of texel updates queued but not yet applied by the render thread. */
    public final AtomicInteger pending = new AtomicInteger();
    public volatile double camX, camZ;

    private final ConcurrentLinkedQueue<Long> invalid = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<Long> invalidCells = new ConcurrentLinkedQueue<>();
    private final ColumnStore store;
    private final ColumnStore.Reader rd;
    private final int levels, res;
    private final long[][] owner;
    private final long[] curBaseX, curBaseZ, lastBaseX, lastBaseZ;
    private final boolean[] need;
    private final int[] order;
    private volatile boolean stop;
    private Batch cur = new Batch();

    public TerrainWorker(ColumnStore store, int levels, int res) {
        super("FarHorizon-Worker");
        setDaemon(true);
        this.store = store;
        this.rd = store.reader();
        this.levels = levels;
        this.res = res;
        this.owner = new long[levels][res * res];
        for (long[] o : owner) Arrays.fill(o, Long.MIN_VALUE);
        this.curBaseX = new long[levels];
        this.curBaseZ = new long[levels];
        this.lastBaseX = new long[levels];
        this.lastBaseZ = new long[levels];
        this.need = new boolean[levels];
        Arrays.fill(need, true);
        Arrays.fill(lastBaseX, Long.MIN_VALUE);
        this.order = buildOrder(res);
    }

    /** Cell offsets inside the window sorted by distance from the window center (nearest first). */
    private static int[] buildOrder(int res) {
        long[] keys = new long[res * res];
        for (int z = 0; z < res; z++) {
            for (int x = 0; x < res; x++) {
                int dx = x - res / 2, dz = z - res / 2;
                keys[z * res + x] = ((long) (dx * dx + dz * dz) << 32) | (z * res + x);
            }
        }
        Arrays.sort(keys);
        int[] o = new int[keys.length];
        for (int i = 0; i < o.length; i++) o[i] = (int) (keys[i] & 0xFFFFFFFFL);
        return o;
    }

    public void invalidateChunk(int chunkX, int chunkZ) {
        invalid.add(((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL));
    }

    /** Refresh exactly one cell of one level (used by the generator preloader). */
    public void invalidateCell(int level, int cx, int cz) {
        invalidCells.add(((long) level << 56) | ((long) (cx & 0xFFFFFFF) << 28) | (cz & 0xFFFFFFFL));
    }

    public void shutdown() {
        stop = true;
        interrupt();
    }

    @Override
    public void run() {
        long lastFlush = System.currentTimeMillis();
        try {
            store.preload(camX, camZ, res, levels); // saved LOD of this world appears at once
        } catch (Throwable t) {
            FarHorizon.LOGGER.warn("Far Horizon: cache preload failed", t);
        }
        while (!stop) {
            try {
                if (FarConfig.enabled && pending.get() < 120_000) pass();
                long now = System.currentTimeMillis();
                if (now - lastFlush > 10_000) {
                    lastFlush = now;
                    store.flushDirty();
                    store.evictFar(camX, camZ, res);
                    rd.reset();
                }
                Thread.sleep(invalidCells.isEmpty() ? 25 : 8);
            } catch (InterruptedException e) {
                break;
            } catch (Throwable t) {
                FarHorizon.LOGGER.error("Far Horizon worker error", t);
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }
    }

    private void publish() {
        if (cur.n == 0) return;
        pending.addAndGet(cur.n);
        out.add(cur);
        cur = new Batch();
    }

    /** Looks one cell up in the store and queues its texel. Marks the cell as owned by its window slot. */
    private void emit(int li, long ccx, long ccz) {
        int idx = (int) (Math.floorMod(ccx, (long) res) + Math.floorMod(ccz, (long) res) * res);
        owner[li][idx] = (ccx << 32) ^ (ccz & 0xFFFFFFFFL);
        long v = rd.get(li, (int) ccx, (int) ccz);
        int water = 0;
        float r = 0f, g = 0f, h = UNKNOWN;
        if (v != 0L && v != ColumnStore.VOID) {
            r = (float) ColumnStore.rgb(v);
            g = (float) ColumnStore.side(v);
            water = ColumnStore.water(v) & 255;
            h = ColumnStore.height(v);
        }
        // wrap tag: which lap of the torus this cell belongs to (8 bits per axis) - see cellAt() in the shader
        int tx = (int) (Math.floorDiv(ccx, (long) res) & 255L);
        int tz = (int) (Math.floorDiv(ccz, (long) res) & 255L);
        float b = (float) (water | (tx << 8) | (tz << 16));

        Batch c = cur;
        if (c.n == BATCH) {
            publish();
            c = cur;
        }
        int i = c.n++;
        c.lvl[i] = li;
        c.idx[i] = idx;
        int o = i * 4;
        c.v[o] = r;
        c.v[o + 1] = g;
        c.v[o + 2] = b;
        c.v[o + 3] = h;
    }

    /** Refreshes exactly the cells that belong to invalidated chunks (if they are inside a level's window). */
    private void drainInvalidations() {
        Long k;
        int cnt = 0;
        while ((k = invalidCells.poll()) != null && cnt++ < 60000) {
            int li = (int) (k >>> 56);
            long x = (k << 8) >> 36, z = (k << 36) >> 36;
            if (li >= levels) continue;
            if (x < curBaseX[li] || x >= curBaseX[li] + res || z < curBaseZ[li] || z >= curBaseZ[li] + res) continue;
            emit(li, x, z);
        }
        int guard = 0;
        while ((k = invalid.poll()) != null && guard++ < 4096) {
            int cx = (int) (k >> 32), cz = (int) (long) k;
            int x0 = cx * 16, z0 = cz * 16;
            for (int li = 0; li < levels; li++) {
                int cell = 1 << li;
                long ax0 = Math.floorDiv(x0, cell), ax1 = Math.floorDiv(x0 + 15, cell);
                long az0 = Math.floorDiv(z0, cell), az1 = Math.floorDiv(z0 + 15, cell);
                for (long az = az0; az <= az1; az++) {
                    if (az < curBaseZ[li] || az >= curBaseZ[li] + res) continue;
                    for (long ax = ax0; ax <= ax1; ax++) {
                        if (ax < curBaseX[li] || ax >= curBaseX[li] + res) continue;
                        emit(li, ax, az);
                    }
                }
            }
        }
    }

    private void pass() {
        double cx = camX, cz = camZ;
        for (int li = 0; li < levels; li++) {
            long cell = 1L << li;
            curBaseX[li] = Math.floorDiv((long) Math.floor(cx), cell) - res / 2;
            curBaseZ[li] = Math.floorDiv((long) Math.floor(cz), cell) - res / 2;
            if (curBaseX[li] != lastBaseX[li] || curBaseZ[li] != lastBaseZ[li]) {
                lastBaseX[li] = curBaseX[li];
                lastBaseZ[li] = curBaseZ[li];
                need[li] = true;
            }
        }
        drainInvalidations();

        int perLevel = Math.max(500, FarConfig.samplesPerPass * 4 / levels);
        for (int li = 0; li < levels; li++) {
            if (!need[li]) continue;
            long baseX = curBaseX[li], baseZ = curBaseZ[li];
            long[] own = owner[li];
            int done = 0;
            boolean complete = true;
            for (int k = 0; k < order.length; k++) {
                int o = order[k];
                long ccx = baseX + (o % res), ccz = baseZ + (o / res);
                int idx = (int) (Math.floorMod(ccx, (long) res) + Math.floorMod(ccz, (long) res) * res);
                if (own[idx] == ((ccx << 32) ^ (ccz & 0xFFFFFFFFL))) continue;
                emit(li, ccx, ccz);
                if (++done >= perLevel) {
                    complete = false;
                    break;
                }
            }
            if (complete) need[li] = false;
        }
        publish();
    }
}
