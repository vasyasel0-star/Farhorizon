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
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;

import java.util.Arrays;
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
    private final SaveIndex index;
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
        this.index = new SaveIndex(DimensionType.getStorageFolder(sl.dimension(), server.getWorldPath(LevelResource.ROOT)).resolve("region"));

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

    private long[] list = new long[1024];
    private int listN;

    private void addCandidate(int dist, int cx, int cz) {
        if (listN == list.length) list = Arrays.copyOf(list, listN * 2);
        list[listN++] = ((long) dist << 42) | ((long) (cx & 0x1FFFFF) << 21) | (cz & 0x1FFFFFL);
    }

    /** Collects the saved chunks that still need reading, nearest first. Walks the region headers, not every chunk of the radius. */
    private void buildList(int camCx, int camCz) {
        listN = 0;
        index.forEachChunk(camCx, camCz, FarConfig.farDistance, (cx, cz) -> {
            long dx = Math.abs(cx * 16L + 8 - (long) worker.camX), dz = Math.abs(cz * 16L + 8 - (long) worker.camZ);
            int f = finestLevel(Math.max(dx, dz));
            if (f < 0) return;
            if (doneLevel.get(ChunkPos.asLong(cx, cz)) <= f) return;
            int testLevel = pickTestLevel(cx, cz, f);
            if (testLevel < 0) return;
            long cell = 1L << testLevel;
            long ex = store.get(testLevel, (int) Math.floorDiv(cx * 16L + 8, cell), (int) Math.floorDiv(cz * 16L + 8, cell));
            if (ex != 0L && !ColumnStore.isApprox(ex)) return; // real data already there
            addCandidate(Math.max(Math.abs(cx - camCx), Math.abs(cz - camCz)), cx, cz);
        });
        Arrays.sort(list, 0, listN);
    }

    @Override
    public void run() {
        int anchorX = Integer.MIN_VALUE, anchorZ = Integer.MIN_VALUE, pos = 0;
        long lastBuild = 0;
        while (!stop) {
            try {
                if (!FarConfig.enabled || !FarConfig.readSavedChunks) {
                    Thread.sleep(500);
                    continue;
                }
                if (worker.pending.get() > 40_000) {
                    Thread.sleep(30);
                    continue;
                }
                int camCx = Math.floorDiv((int) Math.floor(worker.camX), 16);
                int camCz = Math.floorDiv((int) Math.floor(worker.camZ), 16);
                long now = System.currentTimeMillis();
                boolean moved = Math.abs(camCx - anchorX) >= 8 || Math.abs(camCz - anchorZ) >= 8;
                if (pos >= listN && now - lastBuild > 2500 || moved) {
                    anchorX = camCx;
                    anchorZ = camCz;
                    buildList(camCx, camCz);
                    pos = 0;
                    lastBuild = now;
                }
                FarPreload.saveQueue = Math.max(0, listN - pos);
                if (pos >= listN) {
                    Thread.sleep(FarPreload.turbo ? 300 : 1000);
                    continue;
                }
                long e = list[pos++];
                int cx = (int) (((e >> 21) & 0x1FFFFFL) << 43 >> 43), cz = (int) ((e & 0x1FFFFFL) << 43 >> 43);
                handle(cx, cz);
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

    private int pickTestLevel(int cx, int cz, int f) {
        for (int l = f; l < levels; l++) {
            if (l <= 4 || LodWriter.owns(cx, cz, l)) return l;
        }
        return -1;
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

        int testLevel = pickTestLevel(cx, cz, f);
        if (testLevel < 0) {
            doneLevel.put(key, (byte) f);
            return;
        }
        long cell = 1L << testLevel;
        long ex = store.get(testLevel, (int) Math.floorDiv(cx * 16L + 8, cell), (int) Math.floorDiv(cz * 16L + 8, cell));
        if (ex != 0L && !ColumnStore.isApprox(ex)) {
            doneLevel.put(key, (byte) f);
            return;
        }

        long t0 = System.nanoTime();
        long[] cols = readChunk(cx, cz);
        doneLevel.put(key, (byte) f);
        if (cols != null && LodWriter.writeChunk(store, cx, cz, cols, f, levels - 1)) worker.invalidateChunk(cx, cz);
        // normal mode: do not flood the integrated server's IO worker (shared with real chunk loading);
        // "preload" mode runs at full speed
        if (!FarPreload.turbo) {
            LoadGovernor.pace(System.nanoTime() - t0);
            Thread.sleep(Math.max(1, 1000 / Math.max(1, FarConfig.saveReadsPerSec)));
        } else Thread.yield();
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
