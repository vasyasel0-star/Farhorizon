package com.farhorizon.client;

import com.farhorizon.FarConfig;
import com.farhorizon.FarHorizon;
import com.farhorizon.data.ColumnStore;

import java.util.Arrays;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Background thread that keeps the toroidal clipmap textures filled. Per LOD level it walks the cells around the
 * camera nearest-first and, for every cell that is not up to date, looks the terrain up in the ColumnStore
 * (or asks the world generator in singleplayer) and queues a texel update for the render thread.
 * No GL calls here.
 */
public final class TerrainWorker extends Thread {
    public static final float UNKNOWN = -100000f;

    public record Update(int level, int idx, float r, float g, float b, float h) {}

    public final ConcurrentLinkedQueue<Update> out = new ConcurrentLinkedQueue<>();
    public final AtomicInteger pending = new AtomicInteger();
    public volatile double camX, camZ;

    private final ConcurrentLinkedQueue<Long> invalid = new ConcurrentLinkedQueue<>();
    private final ColumnStore store;
    private final GeneratorSampler gen;
    private final int levels, res;
    private final long[][] owner;
    private final int[] order;
    private volatile boolean stop;

    public TerrainWorker(ColumnStore store, GeneratorSampler gen, int levels, int res) {
        super("FarHorizon-Worker");
        setDaemon(true);
        this.store = store;
        this.gen = gen;
        this.levels = levels;
        this.res = res;
        this.owner = new long[levels][res * res];
        for (long[] o : owner) Arrays.fill(o, Long.MIN_VALUE);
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

    public void shutdown() {
        stop = true;
        interrupt();
    }

    @Override
    public void run() {
        long lastFlush = System.currentTimeMillis();
        while (!stop) {
            try {
                if (FarConfig.enabled && pending.get() < 150_000) pass();
                long now = System.currentTimeMillis();
                if (now - lastFlush > 20_000) {
                    lastFlush = now;
                    store.flushDirty();
                    int rr = (int) ((FarConfig.farDistance * 16L + 1024L) / 256L) + 1;
                    store.evictFar(Math.floorDiv((int) camX, 256), Math.floorDiv((int) camZ, 256), rr);
                }
                Thread.sleep(25);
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

    private void drainInvalidations() {
        Long k;
        while ((k = invalid.poll()) != null) {
            int cx = (int) (k >> 32), cz = (int) (long) k;
            int x0 = cx * 16, z0 = cz * 16;
            for (int li = 0; li < levels; li++) {
                int cell = 4 << li;
                int ax0 = Math.floorDiv(x0, cell), ax1 = Math.floorDiv(x0 + 15, cell);
                int az0 = Math.floorDiv(z0, cell), az1 = Math.floorDiv(z0 + 15, cell);
                for (int az = az0; az <= az1; az++) {
                    for (int ax = ax0; ax <= ax1; ax++) {
                        owner[li][Math.floorMod(ax, res) + Math.floorMod(az, res) * res] = Long.MIN_VALUE;
                    }
                }
            }
        }
    }

    private void pass() {
        drainInvalidations();
        double cx = camX, cz = camZ;
        float perLevel = Math.max(100f, (float) FarConfig.samplesPerPass / levels);

        for (int li = 0; li < levels; li++) {
            int cell = 4 << li;
            long baseX = Math.floorDiv((long) Math.floor(cx), (long) cell) - res / 2;
            long baseZ = Math.floorDiv((long) Math.floor(cz), (long) cell) - res / 2;
            long[] own = owner[li];
            float work = 0f;

            for (int k = 0; k < order.length; k++) {
                int o = order[k];
                long ccx = baseX + (o % res), ccz = baseZ + (o / res);
                int idx = Math.floorMod(ccx, res) + Math.floorMod(ccz, res) * res;
                long key = (ccx << 32) ^ (ccz & 0xFFFFFFFFL);
                if (own[idx] == key) continue;
                own[idx] = key;

                // sample point = center of the cell, mapped to the 4x4-block store grid
                long bx = ccx * cell + cell / 2, bz = ccz * cell + cell / 2;
                int sx = (int) Math.floorDiv(bx, 4L), sz = (int) Math.floorDiv(bz, 4L);
                long v = store.get(sx, sz);
                if (v == 0L && gen != null && FarConfig.generateUnloaded) {
                    v = gen.sample(sx * 4 + 2, sz * 4 + 2);
                    if (v != 0L) store.put(sx, sz, v);
                    work += 1f;
                }
                work += 0.02f;

                Update u;
                if (v == 0L) {
                    u = new Update(li, idx, 0f, 0f, 0f, UNKNOWN);
                } else {
                    int rgb = ColumnStore.rgb(v);
                    u = new Update(li, idx,
                            ((rgb >> 16) & 255) / 255f, ((rgb >> 8) & 255) / 255f, (rgb & 255) / 255f,
                            ColumnStore.height(v));
                }
                out.add(u);
                pending.incrementAndGet();
                if (work >= perLevel) break;
            }
        }
    }
}
