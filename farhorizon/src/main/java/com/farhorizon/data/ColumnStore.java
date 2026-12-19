package com.farhorizon.data;

import com.farhorizon.FarHorizon;

import java.io.*;
import java.nio.file.*;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

/**
 * Sparse store of terrain "columns" on a 4x4-block grid: top color + surface height.
 * Regions are 64x64 cells (256x256 blocks), kept in memory and optionally saved to disk (deflate).
 * Entry layout (long): bit 40 = known, bits 24..35 = height + 512, bits 0..23 = RGB. 0 means "unknown".
 */
public final class ColumnStore {
    private static final int MAGIC = 0x46484331; // "FHC1"
    private static final int RS = 64;

    private static final class Region {
        final long[] data = new long[RS * RS];
        volatile boolean dirty;
    }

    private final Path dir; // null = memory only
    private final ConcurrentHashMap<Long, Region> regions = new ConcurrentHashMap<>();

    public ColumnStore(Path dir) {
        this.dir = dir;
        if (dir != null) {
            try {
                Files.createDirectories(dir);
            } catch (IOException e) {
                FarHorizon.LOGGER.warn("Far Horizon: cannot create cache dir {}", dir, e);
            }
        }
    }

    public static long pack(int rgb, int height) {
        int h = Math.max(0, Math.min(4095, height + 512));
        return (1L << 40) | ((long) h << 24) | (rgb & 0xFFFFFF);
    }

    public static int rgb(long v) {
        return (int) (v & 0xFFFFFF);
    }

    public static int height(long v) {
        return (int) ((v >> 24) & 0xFFF) - 512;
    }

    private static long key(int rx, int rz) {
        return ((long) rx << 32) | (rz & 0xFFFFFFFFL);
    }

    private Region region(int rx, int rz) {
        return regions.computeIfAbsent(key(rx, rz), k -> load(rx, rz));
    }

    /** @return packed value, or 0 if unknown. */
    public long get(int sx, int sz) {
        return region(sx >> 6, sz >> 6).data[((sz & 63) << 6) | (sx & 63)];
    }

    /** @return true if the stored value changed. */
    public boolean put(int sx, int sz, long v) {
        Region r = region(sx >> 6, sz >> 6);
        int i = ((sz & 63) << 6) | (sx & 63);
        if (r.data[i] == v) return false;
        r.data[i] = v;
        r.dirty = true;
        return true;
    }

    private Path file(int rx, int rz) {
        return dir.resolve("r." + rx + "." + rz + ".bin");
    }

    private Region load(int rx, int rz) {
        Region r = new Region();
        if (dir == null) return r;
        Path f = file(rx, rz);
        if (!Files.exists(f)) return r;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new InflaterInputStream(Files.newInputStream(f))))) {
            if (in.readInt() != MAGIC) return new Region();
            for (int i = 0; i < r.data.length; i++) r.data[i] = in.readLong();
        } catch (IOException e) {
            FarHorizon.LOGGER.warn("Far Horizon: failed to read {}", f, e);
            return new Region();
        }
        return r;
    }

    private void save(int rx, int rz, Region r) {
        if (dir == null) return;
        Path f = file(rx, rz);
        Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new DeflaterOutputStream(Files.newOutputStream(tmp))))) {
            out.writeInt(MAGIC);
            for (long v : r.data) out.writeLong(v);
        } catch (IOException e) {
            FarHorizon.LOGGER.warn("Far Horizon: failed to write {}", f, e);
            return;
        }
        try {
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            try {
                Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e2) {
                FarHorizon.LOGGER.warn("Far Horizon: failed to move {}", tmp, e2);
            }
        }
    }

    public void flushDirty() {
        for (Map.Entry<Long, Region> e : regions.entrySet()) {
            Region r = e.getValue();
            if (r.dirty) {
                r.dirty = false;
                save((int) (e.getKey() >> 32), (int) (long) e.getKey(), r);
            }
        }
    }

    /** Saves and drops regions further than radiusRegions (Chebyshev) from the camera region. */
    public void evictFar(int camRx, int camRz, int radiusRegions) {
        for (Map.Entry<Long, Region> e : regions.entrySet()) {
            int rx = (int) (e.getKey() >> 32), rz = (int) (long) e.getKey();
            if (Math.abs(rx - camRx) > radiusRegions || Math.abs(rz - camRz) > radiusRegions) {
                Region r = e.getValue();
                if (r.dirty) {
                    r.dirty = false;
                    save(rx, rz, r);
                }
                regions.remove(e.getKey(), r);
            }
        }
    }
}
