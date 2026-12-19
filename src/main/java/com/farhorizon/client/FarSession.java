package com.farhorizon.client;

import com.farhorizon.FarConfig;
import com.farhorizon.FarHorizon;
import com.farhorizon.data.ColumnStore;
import com.mojang.blaze3d.platform.GlStateManager;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.fml.loading.FMLPaths;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;

/** Everything that belongs to one client level: store, worker thread, GPU levels and renderer. */
public final class FarSession {
    private static final int CHUNKS_PER_TICK = 3;

    public final ClientLevel level;
    public final ClipLevel[] levels;
    public final ColumnStore store;
    public final TerrainWorker worker;
    private final FarRenderer renderer;
    private final SaveLoader loader;
    private final ConcurrentLinkedQueue<LevelChunk> scanQueue = new ConcurrentLinkedQueue<>();
    private final int res, levelCount;
    private final boolean diskOn = FarConfig.diskCache, loaderOn = FarConfig.readSavedChunks;

    private long[] sweepOrder;
    private int sweepRadius = -1, sweepCursor;

    private FarSession(ClientLevel level, int res, int levelCount, ColumnStore store, TerrainWorker worker,
                       ClipLevel[] levels, FarRenderer renderer, SaveLoader loader) {
        this.level = level;
        this.res = res;
        this.levelCount = levelCount;
        this.store = store;
        this.worker = worker;
        this.levels = levels;
        this.renderer = renderer;
        this.loader = loader;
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
        FarHorizon.LOGGER.info("Far Horizon: session started (levels={}, grid={}, far={} chunks, saveLoader={}, cache={})",
                count, res, FarConfig.farDistance, loader != null, dir);
        return new FarSession(level, res, count, store, worker, levels, renderer, loader);
    }

    private static String worldId(Minecraft mc) {
        if (mc.getSingleplayerServer() != null) {
            return "sp_" + sanitize(mc.getSingleplayerServer().getWorldData().getLevelName());
        }
        ServerData sd = mc.getCurrentServer();
        return "mp_" + sanitize(sd != null ? sd.ip : "unknown");
    }

    private static String sanitize(String s) {
        return s.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    /** True when the config changed in a way that needs the session (GPU levels, worker, cache) rebuilt. */
    public boolean isStale() {
        int r = FarConfig.gridRes();
        return r != res
                || FarConfig.levelCount(r) != levelCount
                || FarConfig.diskCache != diskOn
                || FarConfig.readSavedChunks != loaderOn;
    }

    public void tick(Minecraft mc) {
        if (mc.player == null) return;
        worker.camX = mc.player.getX();
        worker.camZ = mc.player.getZ();
        for (int n = 0; n < 8; n++) {
            LevelChunk q = scanQueue.poll();
            if (q == null) break;
            ChunkScanner.scan(level, q, store, worker, levelCount);
        }
        sweep(mc);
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
        int prevActive = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GlStateManager._activeTexture(GL13.GL_TEXTURE0);
        int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        try {
            Vec3 p = cam.getPosition();
            worker.camX = p.x;
            worker.camZ = p.z;

            TerrainWorker.Update u;
            while ((u = worker.out.poll()) != null) {
                worker.pending.decrementAndGet();
                levels[u.level()].apply(u);
            }
            for (ClipLevel l : levels) l.upload(FarConfig.uploadRows);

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
        if (loader != null) loader.shutdown();
        worker.shutdown();
        store.flushDirty();
        for (ClipLevel l : levels) l.delete();
        renderer.delete();
        FarHorizon.LOGGER.info("Far Horizon: session closed");
    }
}
