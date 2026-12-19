package com.farhorizon.client;

import com.farhorizon.FarConfig;
import com.farhorizon.FarHorizon;
import com.farhorizon.data.ColumnStore;
import com.mojang.serialization.Codec;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;

import java.util.Optional;

/**
 * Singleplayer only: reads the REAL terrain of chunks that are not loaded from the world save on disk
 * (no chunk loading, no generation - chunks that were never saved simply stay empty). Works outward from the
 * camera in rings, nearest first, and writes into the LOD store. Old-format worlds are upgraded in memory.
 */
public final class SaveLoader extends Thread {
    private final MinecraftServer server;
    private final ServerLevel sl;
    private final ClientLevel cl;
    private final ColumnStore store;
    private final TerrainWorker worker;
    private final int levels, res;
    private final Codec<PalettedContainer<BlockState>> blockCodec;
    private final Codec<PalettedContainerRO<Holder<Biome>>> biomeCodec;
    private final Biome plains;
    private final Long2ByteOpenHashMap doneLevel = new Long2ByteOpenHashMap();
    private volatile boolean stop;

    public SaveLoader(MinecraftServer server, ServerLevel sl, ClientLevel cl, ColumnStore store, TerrainWorker worker,
                      int levels, int res) {
        super("FarHorizon-SaveLoader");
        setDaemon(true);
        setPriority(Thread.MIN_PRIORITY);
        this.server = server;
        this.sl = sl;
        this.cl = cl;
        this.store = store;
        this.worker = worker;
        this.levels = levels;
        this.res = res;
        doneLevel.defaultReturnValue((byte) 127);

        Registry<Biome> reg = sl.registryAccess().registryOrThrow(Registries.BIOME);
        Holder<Biome> plainsHolder = reg.getHolderOrThrow(Biomes.PLAINS);
        this.plains = plainsHolder.value();
        this.biomeCodec = PalettedContainer.codecRO(reg.asHolderIdMap(), reg.holderByNameCodec(),
                PalettedContainer.Strategy.SECTION_BIOMES, plainsHolder);
        this.blockCodec = PalettedContainer.codecRW(Block.BLOCK_STATE_REGISTRY, BlockState.CODEC,
                PalettedContainer.Strategy.SECTION_STATES, Blocks.AIR.defaultBlockState());
    }

    public void shutdown() {
        stop = true;
        interrupt();
    }

    @Override
    public void run() {
        int anchorX = Integer.MIN_VALUE, anchorZ = Integer.MIN_VALUE, ring = 0;
        while (!stop) {
            try {
                if (!FarConfig.enabled || !FarConfig.readSavedChunks || worker.pending.get() > 40_000) {
                    Thread.sleep(500);
                    continue;
                }
                int camCx = Math.floorDiv((int) Math.floor(worker.camX), 16);
                int camCz = Math.floorDiv((int) Math.floor(worker.camZ), 16);
                if (Math.abs(camCx - anchorX) >= 3 || Math.abs(camCz - anchorZ) >= 3) {
                    anchorX = camCx;
                    anchorZ = camCz;
                    ring = 0;
                }
                if (ring > FarConfig.farDistance) {
                    Thread.sleep(1000);
                    continue;
                }
                doRing(anchorX, anchorZ, ring);
                ring++;
            } catch (InterruptedException e) {
                break;
            } catch (Throwable t) {
                FarHorizon.LOGGER.error("Far Horizon save loader error", t);
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }
    }

    private void doRing(int ax, int az, int r) throws InterruptedException {
        if (r == 0) {
            handle(ax, az);
            return;
        }
        for (int i = -r; i <= r && !stop; i++) {
            handle(ax + i, az - r);
            handle(ax + i, az + r);
        }
        for (int i = -r + 1; i <= r - 1 && !stop; i++) {
            handle(ax - r, az + i);
            handle(ax + r, az + i);
        }
    }

    /** Finest LOD level whose clipmap window contains a chunk at this block distance, or -1 if beyond all levels. */
    private int finestLevel(long dist) {
        for (int i = 0; i < levels; i++) {
            long half = ((res / 2) - 4L) << i;
            if (dist <= half) return i;
        }
        return -1;
    }

    private void handle(int cx, int cz) throws InterruptedException {
        long key = ChunkPos.asLong(cx, cz);
        long dx = Math.abs(cx * 16L + 8 - (long) worker.camX), dz = Math.abs(cz * 16L + 8 - (long) worker.camZ);
        int f = finestLevel(Math.max(dx, dz));
        if (f < 0) return;
        if (doneLevel.get(key) <= f) return;
        if (cl.getChunkSource().hasChunk(cx, cz)) return; // loaded chunks are scanned from memory

        // which level do we test for "already known"? chunks beyond 16-block cells only write the cells they own
        int testLevel = -1;
        for (int l = f; l < levels; l++) {
            if (l <= 4 || LodWriter.owns(cx, cz, l)) {
                testLevel = l;
                break;
            }
        }
        if (testLevel < 0) {
            doneLevel.put(key, (byte) f);
            return;
        }
        long cell = 1L << testLevel;
        int tx = (int) Math.floorDiv(cx * 16L + 8, cell), tz = (int) Math.floorDiv(cz * 16L + 8, cell);
        if (store.get(testLevel, tx, tz) != 0L) {
            doneLevel.put(key, (byte) f);
            return;
        }

        long[] cols = readChunk(cx, cz);
        doneLevel.put(key, (byte) f);
        if (cols != null && LodWriter.writeChunk(store, cx, cz, cols, f, levels - 1)) worker.invalidateChunk(cx, cz);
        // do not flood the integrated server's IO worker: it is shared with real chunk loading
        Thread.sleep(Math.max(1, 1000 / Math.max(1, FarConfig.saveReadsPerSec)));
    }

    /** @return 256 packed columns, or null if the chunk is not in the save / not fully generated / unreadable. */
    private long[] readChunk(int cx, int cz) {
        try {
            ChunkMap cm = sl.getChunkSource().chunkMap;
            Optional<CompoundTag> raw = cm.read(new ChunkPos(cx, cz)).get();
            if (raw.isEmpty()) return null;
            CompoundTag tag = cm.upgradeChunkTag(sl.dimension(), () -> server.overworld().getDataStorage(), raw.get(),
                    sl.getChunkSource().getGenerator().getTypeNameForDataFixer());
            if (!tag.getString("Status").contains("full")) return null;

            NbtChunk chunk = new NbtChunk(tag, sl.getMinSection(), sl.getSectionsCount(), blockCodec, biomeCodec, plains);
            if (chunk.isEmpty()) return null;
            int minY = sl.getMinBuildHeight(), startY = chunk.topY();
            long[] cols = new long[256];
            boolean any = false;
            for (int lz = 0; lz < 16; lz++) {
                for (int lx = 0; lx < 16; lx++) {
                    long v = ColumnSampler.sample(chunk, cx * 16 + lx, cz * 16 + lz, startY, minY);
                    cols[lz * 16 + lx] = v;
                    if (v != 0L) any = true;
                }
            }
            return any ? cols : null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Throwable t) {
            return null;
        }
    }
}
