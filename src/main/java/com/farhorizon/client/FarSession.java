package com.farhorizon.client;

import com.farhorizon.FarConfig;
import com.farhorizon.FarHorizon;
import com.farhorizon.data.ColumnStore;
import com.mojang.blaze3d.platform.GlStateManager;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.fml.loading.FMLPaths;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;

/** Everything that belongs to one client level: store, worker thread, GPU levels and renderer. */
public final class FarSession {
    private static final int CHUNKS_PER_TICK = 1;

    public final ClientLevel level;
    public final ClipLevel[] levels;
    public final ColumnStore store;
    public final CoverMask mask;
    public final LodOverlay overlay = new LodOverlay();
    public final TerrainWorker worker;
    private final FarRenderer renderer;
    private final SaveLoader loader;
    private final LodGenerator generator;
    private final Path cacheDir;
    private final ConcurrentLinkedQueue<LevelChunk> scanQueue = new ConcurrentLinkedQueue<>();
    private final int res, levelCount;
    private final boolean diskOn = FarConfig.diskCache, loaderOn = FarConfig.readSavedChunks, genOn = FarConfig.generateFromSeed;

    private int tickCount;
    private long[] sweepOrder;
    private int sweepRadius = -1, sweepCursor;

    private FarSession(ClientLevel level, int res, int levelCount, ColumnStore store, TerrainWorker worker,
                       ClipLevel[] levels, FarRenderer renderer, SaveLoader loader, LodGenerator generator, Path cacheDir, CoverMask mask) {
        this.level = level;
        this.mask = mask;
        this.res = res;
        this.levelCount = levelCount;
        this.store = store;
        this.worker = worker;
        this.levels = levels;
        this.renderer = renderer;
        this.loader = loader;
        this.generator = generator;
        this.cacheDir = cacheDir;
    }

    public static FarSession create(ClientLevel level) {
        Minecraft mc = Minecraft.getInstance();
        int res = FarConfig.gridRes();
        int count = FarConfig.levelCount(res);

        Path dir = null;
        if (FarConfig.diskCache) {
            dir = FMLPaths.GAMEDIR.get().resolve("farhorizon").resolve(worldId(mc)).resolve(sanitize(level.dimension().location().toString()));
        }
        ColumnStore store = new ColumnStore(dir);

        ClipLevel[] levels = new ClipLevel[count];
        for (int i = 0; i < count; i++) levels[i] = new ClipLevel(i, res);
        FarRenderer renderer = new FarRenderer(res);
        CoverMask mask = new CoverMask();

        TerrainWorker worker = new TerrainWorker(store, count, res);
        if (mc.player != null) {
            worker.camX = mc.player.getX();
            worker.camZ = mc.player.getZ();
        }
        worker.start();

        SaveLoader loader = null;
        if (FarConfig.readSavedChunks && mc.getSingleplayerServer() != null) {
            ServerLevel sl = mc.getSingleplayerServer().getLevel(level.dimension());
            if (sl != null) {
                try {
                    loader = new SaveLoader(mc.getSingleplayerServer(), sl, level, store, worker, count, res);
                    loader.start();
                } catch (Throwable t) {
                    FarHorizon.LOGGER.error("Far Horizon: save loader failed to start", t);
                    loader = null;
                }
            }
        }
        LodGenerator generator = null;
        LodWriter.preferGenerated = false;
        FarPreload.reset();
        if (mc.getSingleplayerServer() != null) {
            FarPreload.available = true;
            if (FarConfig.generateFromSeed) {
                try {
                    GeneratorSampler gs = GeneratorSampler.create(level);
                    if (gs != null) {
                        LodWriter.preferGenerated = true;
                        generator = new LodGenerator(gs, store, worker, count, res);
                        generator.start();
                    }
                } catch (Throwable t) {
                    FarHorizon.LOGGER.error("Far Horizon: LOD generator failed to start", t);
                    generator = null;
                }
            }
        }
        FarHorizon.LOGGER.info("Far Horizon: session started (levels={}, grid={}, far={} chunks, saveLoader={}, cache={})",
                count, res, FarConfig.farDistance, loader != null, dir);
        return new FarSession(level, res, count, store, worker, levels, renderer, loader, generator, dir, mask);
    }

    /**
     * Unique id of the world for the cache folder. Uses the save FOLDER name plus the seed (the display name is not
     * unique and non-latin names used to collapse into the same folder, mixing LODs of different worlds).
     */
    private static String worldId(Minecraft mc) {
        MinecraftServer srv = mc.getSingleplayerServer();
        if (srv != null) {
            String folder = srv.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName().toString();
            return "sp_" + sanitize(folder) + "_" + Long.toHexString(srv.overworld().getSeed());
        }
        ServerData sd = mc.getCurrentServer();
        return "mp_" + sanitize(sd != null ? sd.ip : "unknown");
    }

    /** Safe file name; a hash of the original keeps different non-latin names apart. */
    private static String sanitize(String s) {
        return s.replaceAll("[^A-Za-z0-9._-]", "_") + "_" + Integer.toHexString(s.hashCode());
    }

    public Path cacheDir() {
        return cacheDir;
    }

    /** True when the config changed in a way that needs the session (GPU levels, worker, cache) rebuilt. */
    public boolean isStale() {
        int r = FarConfig.gridRes();
        return r != res
                || FarConfig.levelCount(r) != levelCount
                || FarConfig.diskCache != diskOn
                || FarConfig.readSavedChunks != loaderOn
                || FarConfig.generateFromSeed != genOn;
    }

    public void tick(Minecraft mc) {
        if (mc.player == null) return;
        tickCount++;
        LoadGovernor.update();
        worker.camX = mc.player.getX();
        worker.camZ = mc.player.getZ();

        // Scan loaded chunks into the LOD store with a TIME budget (not a count), so a burst of chunk loads while
        // flying fast can never stall the client tick.
        long deadline = System.nanoTime() + FarConfig.scanBudgetMs * 1_000_000L;
        do {
            LevelChunk q = scanQueue.poll();
            if (q == null) break;
            ChunkScanner.scan(level, q, store, worker, levelCount);
        } while (System.nanoTime() < deadline);
        if (scanQueue.isEmpty() && System.nanoTime() < deadline) sweep(mc);

        int rd = mc.options.getEffectiveRenderDistance();
        int limit = Math.min(rd - FarConfig.vanillaOverlap - 1, CoverMask.S / 2 - 2);
        ChunkPos pc = mc.player.chunkPosition();
        mask.update(level, pc.x, pc.z, limit, FarConfig.fillGaps ? 25 : 0, tickCount);
        FarPreload.vanillaRadiusBlocks = Math.max(0, (rd - FarConfig.vanillaOverlap) * 16);
        // preload mode finishes by itself
        if (FarPreload.turbo && FarPreload.genDone && FarPreload.saveQueue == 0 && worker.pending.get() == 0) {
            FarPreload.turbo = false;
            FarPreload.doneAtMillis = System.currentTimeMillis();
        }
    }

    /** Chunk load/unload events queue the chunk here; a few are scanned per tick to avoid hitches. */
    public void enqueue(LevelChunk chunk) {
        if (scanQueue.size() < 20000) scanQueue.add(chunk);
    }

    /** Re-scans a few loaded chunks per tick (nearest first, cycling) so edits and missed load events get picked up. */
    private void sweep(Minecraft mc) {
        int rd = mc.options.getEffectiveRenderDistance();
        if (rd != sweepRadius || sweepOrder == null) {
            sweepRadius = rd;
            sweepCursor = 0;
            List<int[]> offs = new ArrayList<>();
            for (int dx = -rd; dx <= rd; dx++) {
                for (int dz = -rd; dz <= rd; dz++) {
                    if (dx * dx + dz * dz <= rd * rd) offs.add(new int[]{dx, dz});
                }
            }
            offs.sort((a, b) -> Integer.compare(a[0] * a[0] + a[1] * a[1], b[0] * b[0] + b[1] * b[1]));
            sweepOrder = new long[offs.size()];
            for (int i = 0; i < sweepOrder.length; i++) {
                sweepOrder[i] = ((long) offs.get(i)[0] << 32) | (offs.get(i)[1] & 0xFFFFFFFFL);
            }
        }
        ChunkPos pc = mc.player.chunkPosition();
        for (int n = 0; n < CHUNKS_PER_TICK; n++) {
            long o = sweepOrder[sweepCursor];
            sweepCursor = (sweepCursor + 1) % sweepOrder.length;
            LevelChunk c = level.getChunkSource().getChunk(pc.x + (int) (o >> 32), pc.z + (int) (long) o, ChunkStatus.FULL, false);
            if (c != null) ChunkScanner.scan(level, c, store, worker, levelCount);
        }
    }

    /** Called from the render thread at the right render stage. */
    public void render(Matrix4f view, Matrix4f proj, Camera cam, float partialTick) {
        // We bind our own textures; put the texture state back afterwards (matters when a shader pack is active).
        LoadGovernor.frame();
        int prevActive = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GlStateManager._activeTexture(GL13.GL_TEXTURE0);
        int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        try {
            Vec3 p = cam.getPosition();
            worker.camX = p.x;
            worker.camZ = p.z;

            // apply worker results with a time budget; the rest simply waits for the next frame
            long deadline = System.nanoTime() + (FarPreload.turbo ? 6_000_000L : worker.pending.get() > 50_000 ? 3_000_000L : 1_500_000L);
            TerrainWorker.Batch bt;
            while (System.nanoTime() < deadline && (bt = worker.out.poll()) != null) {
                for (int i = 0, o = 0; i < bt.n; i++, o += 4) {
                    levels[bt.lvl[i]].set(bt.idx[i], bt.v[o], bt.v[o + 1], bt.v[o + 2], bt.v[o + 3]);
                }
                worker.pending.addAndGet(-bt.n);
            }
            // nearest (finest) levels get the upload budget first
            int texels = FarConfig.uploadRows * res * 2;
            for (ClipLevel l : levels) {
                if (texels <= 0) break;
                texels -= l.upload(texels);
            }
            mask.upload();

            if (renderer.isOk()) renderer.draw(this, view, proj, cam, partialTick);
        } finally {
            GlStateManager._bindTexture(prevTex);
            GlStateManager._activeTexture(prevActive);
        }
    }

    public void disableRenderer() {
        renderer.disable();
    }

    public void close() {
        close(true);
    }

    /** Stops everything and deletes this world's LOD cache from disk. */
    public void closeAndWipe() {
        close(false);
        if (cacheDir == null) return;
        try (java.util.stream.Stream<Path> walk = Files.walk(cacheDir)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException e) {
            FarHorizon.LOGGER.warn("Far Horizon: could not fully delete {}", cacheDir, e);
        }
    }

    private void close(boolean flush) {
        FarPreload.reset();
        if (loader != null) loader.shutdown();
        if (generator != null) generator.shutdown();
        worker.shutdown();
        try {
            worker.join(1500);
            if (generator != null) generator.join(500);
            if (loader != null) loader.join(500);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        if (flush) store.flushDirty();
        for (ClipLevel l : levels) l.delete();
        mask.delete();
        overlay.delete();
        renderer.delete();
        FarHorizon.LOGGER.info("Far Horizon: session closed");
    }
}
