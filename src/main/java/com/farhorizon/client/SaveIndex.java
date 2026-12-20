package com.farhorizon.client;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Knows which chunks exist in the world save by reading only the 4 KB header of every region file (r.X.Z.mca).
 * This lets the loader walk the chunks that really exist instead of probing every chunk of a huge radius.
 * Used from the SaveLoader thread only.
 */
final class SaveIndex {
    interface ChunkConsumer {
        void accept(int cx, int cz);
    }

    private static final Pattern NAME = Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mca");

    private static final class Reg {
        final long[] bits = new long[16];
        long mtime = Long.MIN_VALUE, checkedAt;
    }

    private final Path regionDir;
    private final HashMap<Long, Reg> regs = new HashMap<>();

    SaveIndex(Path regionDir) {
        this.regionDir = regionDir;
    }

    /** Calls the consumer for every saved chunk whose chebyshev distance (in chunks) to (camCx, camCz) is <= radius. */
    void forEachChunk(int camCx, int camCz, int radius, ChunkConsumer out) {
        if (!Files.isDirectory(regionDir)) return;
        long now = System.currentTimeMillis();
        try (Stream<Path> files = Files.list(regionDir)) {
            for (Path f : (Iterable<Path>) files::iterator) {
                Matcher m = NAME.matcher(f.getFileName().toString());
                if (!m.matches()) continue;
                int rx = Integer.parseInt(m.group(1)), rz = Integer.parseInt(m.group(2));
                int x0 = rx * 32, z0 = rz * 32;
                if (x0 + 31 < camCx - radius || x0 > camCx + radius || z0 + 31 < camCz - radius || z0 > camCz + radius) continue;

                long key = ((long) rx << 32) | (rz & 0xFFFFFFFFL);
                Reg r = regs.computeIfAbsent(key, k -> new Reg());
                if (now - r.checkedAt > 3000) {
                    r.checkedAt = now;
                    long mt;
                    try {
                        mt = Files.getLastModifiedTime(f).toMillis();
                    } catch (IOException e) {
                        continue;
                    }
                    if (mt != r.mtime) {
                        r.mtime = mt;
                        readHeader(f, r);
                    }
                }
                for (int i = 0; i < 1024; i++) {
                    if ((r.bits[i >> 6] & (1L << (i & 63))) == 0L) continue;
                    int cx = x0 + (i & 31), cz = z0 + (i >> 5);
                    if (Math.abs(cx - camCx) <= radius && Math.abs(cz - camCz) <= radius) out.accept(cx, cz);
                }
            }
        } catch (IOException ignored) {
        }
    }

    private static void readHeader(Path f, Reg r) {
        java.util.Arrays.fill(r.bits, 0L);
        try (FileChannel ch = FileChannel.open(f, StandardOpenOption.READ)) {
            ByteBuffer buf = ByteBuffer.allocate(4096);
            int total = 0;
            while (total < 4096) {
                int n = ch.read(buf, total);
                if (n < 0) break;
                total += n;
            }
            if (total < 4096) return;
            buf.flip();
            for (int i = 0; i < 1024; i++) {
                if (buf.getInt(i * 4) != 0) r.bits[i >> 6] |= 1L << (i & 63);
            }
        } catch (IOException ignored) {
        }
    }
}
