package com.farhorizon.data;

import com.farhorizon.FarHorizon;

import java.io.*;
import java.nio.file.*;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

/**
 * Sparse store of terrain "columns", one mip level per LOD level: at level L one cell is (1 << L) blocks wide.
 * Regions are 64x64 cells, kept in memory and optionally saved to disk (deflate), one file per region and level.
 *
 * Entry layout (long), 0 means "unknown":
 *   bits  0..23  top color RGB
 *   bits 24..35  surface height + 512
 *   bits 36..43  water depth (0 = no water)
 *   bits 44..58  wall color RGB555 (color of the column's sides, used on steep slopes / building facades)
 *   bit  59      approximate (made from the world generator, not from real blocks) - real data always replaces it
 *   bit  60      known
 */
public final class ColumnStore {
    private static final int MAGIC = 0x46484333; // "FHC3": colours/heights of older caches were wrong, they are rebuilt
    private static final int RS = 64;

    private record RKey(int level, int rx, int rz) {}

    private static final class Region {
        final long[] data = new long[RS * RS];
        volatile boolean dirty;
    }

    private final Path dir; // null = memory only
    private final ConcurrentHashMap<RKey, Region> regions = new ConcurrentHashMap<>();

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

    public static final long APPROX = 1L << 59;
    /** "Sampled, nothing to draw here" (void). Remembered so it is never sampled again. Treated as unknown by the renderer. */
    public static final long VOID = (1L << 60) | APPROX;

    /** Quick coarse preview from the generator; the generator replaces it with the finer version later. Always also APPROX. */
    public static final long LOW = 1L << 61;

    public static boolean isLow(long v) {
        return (v & LOW) != 0L;
    }

    public static boolean isVoid(long v) {
        return (v & ~LOW) == VOID;
    }

    public static boolean isApprox(long v) {
        return (v & APPROX) != 0L;
    }

    public static long pack(int topRgb, int sideRgb, int height, int waterDepth) {
        int h = Math.max(0, Math.min(4095, height + 512));
        int wd = Math.max(0, Math.min(255, waterDepth));
        long s = (((sideRgb >> 19) & 31) << 10) | (((sideRgb >> 11) & 31) << 5) | ((sideRgb >> 3) & 31);
        return (1L << 60) | (s << 44) | ((long) wd << 36) | ((long) h << 24) | (topRgb & 0xFFFFFF);
    }

    public static int rgb(long v) {
        return (int) (v & 0xFFFFFF);
    }

    public static int height(long v) {
        return (int) ((v >> 24) & 0xFFF) - 512;
    }

    public static int water(long v) {
        return (int) ((v >> 36) & 0xFF);
    }

    /** Wall color expanded back to 8 bits per channel. */
    public static int side(long v) {
        int s = (int) ((v >> 44) & 0x7FFF);
        int r = (s >> 10) & 31, g = (s >> 5) & 31, b = s & 31;
        return (((r << 3) | (r >> 2)) << 16) | (((g << 3) | (g >> 2)) << 8) | ((b << 3) | (b >> 2));
    }

    /** Per-thread reader with a one-region cache: no key allocation and no map lookup for neighbouring cells. */
    public static final class Reader {
        private final ColumnStore store;
        private int lvl = Integer.MIN_VALUE, rx, rz;
        private Region reg;

        private Reader(ColumnStore store) {
            this.store = store;
        }

        public long get(int level, int cx, int cz) {
            int x = cx >> 6, z = cz >> 6;
            if (reg == null || level != lvl || x != rx || z != rz) {
                reg = store.region(level, x, z);
                lvl = level;
                rx = x;
                rz = z;
            }
            return reg.data[((cz & 63) << 6) | (cx & 63)];
        }

        /** Must be called after regions may have been evicted. */
        public void reset() {
            reg = null;
        }
    }

    public Reader reader() {
        return new Reader(this);
    }

    private Region region(int level, int rx, int rz) {
        RKey k = new RKey(level, rx, rz);
        Region r = regions.get(k);
        if (r != null) return r;
        Region n = load(k); // disk read happens OUTSIDE the map lock, so other threads are never blocked by it
        Region prev = regions.putIfAbsent(k, n);
        return prev != null ? prev : n;
    }

    /** Reads every saved region of the clipmap windows around the camera in parallel (call from a background thread). */
    public void preload(double camX, double camZ, int res, int levels) {
        if (dir == null) return;
        List<RKey> keys = new ArrayList<>();
        for (int li = 0; li < levels; li++) {
            long cell = 1L << li;
            long x0 = Math.floorDiv((long) Math.floor(camX), cell) - res / 2, z0 = Math.floorDiv((long) Math.floor(camZ), cell) - res / 2;
            for (long rz = z0 >> 6; rz <= (z0 + res) >> 6; rz++) {
                for (long rx = x0 >> 6; rx <= (x0 + res) >> 6; rx++) {
                    RKey k = new RKey(li, (int) rx, (int) rz);
                    if (Files.exists(file(k))) keys.add(k);
                }
            }
        }
        keys.parallelStream().forEach(k -> region(k.level(), k.rx(), k.rz()));
    }

    /** @return packed value, or 0 if unknown. */
    public long get(int level, int cx, int cz) {
        return region(level, cx >> 6, cz >> 6).data[((cz & 63) << 6) | (cx & 63)];
    }

    /** @return true if the stored value changed. */
    public boolean put(int level, int cx, int cz, long v) {
        Region r = region(level, cx >> 6, cz >> 6);
        int i = ((cz & 63) << 6) | (cx & 63);
        synchronized (r) {
            if (r.data[i] == v) return false;
            r.data[i] = v;
            r.dirty = true;
            return true;
        }
    }

    /** Writes only if the cell is still unknown (used for approximate data so it never overwrites real terrain). */
    public boolean putIfUnknown(int level, int cx, int cz, long v) {
        Region r = region(level, cx >> 6, cz >> 6);
        int i = ((cz & 63) << 6) | (cx & 63);
        synchronized (r) {
            if (r.data[i] != 0L) return false;
            r.data[i] = v;
            r.dirty = true;
            return true;
        }
    }

    /** Writes when the cell is unknown or only holds a coarse generator preview. */
    public boolean putIfUnknownOrLow(int level, int cx, int cz, long v) {
        Region r = region(level, cx >> 6, cz >> 6);
        int i = ((cz & 63) << 6) | (cx & 63);
        synchronized (r) {
            long ex = r.data[i];
            if (ex != 0L && !isLow(ex)) return false;
            r.data[i] = v;
            r.dirty = true;
            return true;
        }
    }

    private Path file(RKey k) {
        return dir.resolve("L" + k.level() + ".r." + k.rx() + "." + k.rz() + ".bin");
    }

    private Region load(RKey k) {
        Region r = new Region();
        if (dir == null) return r;
        Path f = file(k);
        if (!Files.exists(f)) return r;
        try (InputStream in = new InflaterInputStream(new BufferedInputStream(Files.newInputStream(f), 1 << 16))) {
            byte[] raw = in.readAllBytes();
            if (raw.length < 4 + RS * RS * 8) return new Region();
            ByteBuffer bb = ByteBuffer.wrap(raw);
            if (bb.getInt() != MAGIC) return new Region();
            bb.asLongBuffer().get(r.data);
        } catch (IOException e) {
            FarHorizon.LOGGER.warn("Far Horizon: failed to read {}", f, e);
            return new Region();
        }
        return r;
    }

    private void save(RKey k, Region r) {
        if (dir == null) return;
        Path f = file(k);
        Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
        ByteBuffer bb = ByteBuffer.allocate(4 + RS * RS * 8);
        bb.putInt(MAGIC);
        synchronized (r) {
            bb.asLongBuffer().put(r.data);
        }
        bb.position(0);
        Deflater def = new Deflater(Deflater.BEST_SPEED);
        try (OutputStream out = new DeflaterOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp), 1 << 16), def)) {
            out.write(bb.array(), 0, bb.capacity());
        } catch (IOException e) {
            FarHorizon.LOGGER.warn("Far Horizon: failed to write {}", f, e);
            return;
        } finally {
            def.end();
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
        for (Map.Entry<RKey, Region> e : regions.entrySet()) {
            Region r = e.getValue();
            if (r.dirty) {
                r.dirty = false;
                save(e.getKey(), r);
            }
        }
    }

    /** Saves and drops regions that lie outside the clipmap window of their level (plus a margin). */
    public void evictFar(double camX, double camZ, int res) {
        for (Map.Entry<RKey, Region> e : regions.entrySet()) {
            RKey k = e.getKey();
            double cell = (double) (1L << k.level());
            double cx = (k.rx() * 64.0 + 32.0) * cell, cz = (k.rz() * 64.0 + 32.0) * cell;
            double limit = (res / 2.0 + 96.0) * cell;
            if (Math.abs(cx - camX) > limit || Math.abs(cz - camZ) > limit) {
                Region r = e.getValue();
                if (r.dirty) {
                    r.dirty = false;
                    save(k, r);
                }
                regions.remove(k, r);
            }
        }
    }
}
