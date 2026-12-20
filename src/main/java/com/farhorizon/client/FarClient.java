package com.farhorizon.client;

import com.farhorizon.FarConfig;
import com.farhorizon.FarHorizon;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RenderGuiEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.level.ChunkEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/** Forge-bus event glue (client only). */
@Mod.EventBusSubscriber(modid = FarHorizon.MOD_ID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FarClient {
    private static FarSession session;
    private static ClientLevel failedFor;
    private static boolean warnedIncompat, warnedRender;

    private FarClient() {}

    public static FarSession session() {
        return session;
    }

    /** Deletes the LOD cache of the current world and starts a fresh session next tick. */
    public static void wipeCurrentWorld() {
        if (session != null) {
            try {
                session.closeAndWipe();
            } catch (Throwable t) {
                FarHorizon.LOGGER.error("Far Horizon: error while wiping LOD cache", t);
            }
            session = null;
        }
        failedFor = null;
    }

    private static void compositeOverlay() {
        FarSession s = session;
        if (s != null) {
            try {
                s.overlay.composite();
            } catch (Throwable t) {
                FarHorizon.LOGGER.error("Far Horizon: overlay composite error", t);
            }
        }
    }

    /** The shader pack has finished by now: lay the LOD picture over the final image, below the GUI. */
    @SubscribeEvent
    public static void onGuiPre(RenderGuiEvent.Pre e) {
        compositeOverlay();
    }

    @SubscribeEvent
    public static void onGui(RenderGuiEvent.Post e) {
        boolean running = FarPreload.turbo;
        if (!running && System.currentTimeMillis() - FarPreload.doneAtMillis > 6000) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.options.hideGui || mc.screen != null) return;
        String text = running
                ? "Far Horizon: идёт прогрузка LOD " + Math.round(FarPreload.genProgress * 100f) + "% (в очереди чтения сохранения: " + FarPreload.saveQueue + ")"
                : "Far Horizon: LOD прогружены";
        e.getGuiGraphics().drawString(mc.font, text, 6, 6, running ? 0xFFFFFF : 0x55FF55, true);
    }

    private static boolean incompatible() {
        // With shaderCompat on we draw into the pack's G-buffer (see FarRenderer). With it off, keep the old behaviour.
        if (!FarConfig.shaderCompat && ShaderCompat.packInUse()) {
            if (!warnedIncompat) {
                warnedIncompat = true;
                FarHorizon.LOGGER.warn("Far Horizon: shader pack active and shaderCompat is off - far terrain is disabled.");
            }
            return true;
        }
        return false;
    }

    private static void close() {
        if (session != null) {
            try {
                session.close();
            } catch (Throwable t) {
                FarHorizon.LOGGER.error("Far Horizon: error while closing session", t);
            }
            session = null;
        }
    }

    @SubscribeEvent
    public static void onTick(TickEvent.ClientTickEvent e) {
        if (e.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getInstance();
        ClientLevel lvl = mc.level;
        boolean want = FarConfig.enabled && lvl != null && mc.player != null && !incompatible()
                && !lvl.dimensionType().hasCeiling(); // Оверворлд и Энд (без потолка); Незер не поддерживается
        if (!want) {
            close();
            return;
        }
        if (session != null && (session.level != lvl || session.isStale())) close();
        if (session == null && failedFor != lvl) {
            try {
                session = FarSession.create(lvl);
            } catch (Throwable t) {
                failedFor = lvl;
                FarHorizon.LOGGER.error("Far Horizon: failed to start session", t);
            }
        }
        if (session != null) session.tick(mc);
    }

    @SubscribeEvent
    public static void onRender(RenderLevelStageEvent e) {
        if (e.getStage() == RenderLevelStageEvent.Stage.AFTER_LEVEL) {
            // F1 (hidden GUI) never fires the GUI event, so lay the overlay over the picture here instead
            if (Minecraft.getInstance().options.hideGui) compositeOverlay();
            return;
        }
        if (e.getStage() != RenderLevelStageEvent.Stage.AFTER_SOLID_BLOCKS) return;
        FarSession s = session;
        if (s == null || ShaderCompat.shadowPass()) return;
        try {
            s.render(e.getPoseStack().last().pose(), e.getProjectionMatrix(), e.getCamera(), e.getPartialTick());
        } catch (Throwable t) {
            if (!warnedRender) {
                warnedRender = true;
                FarHorizon.LOGGER.error("Far Horizon: render error, far terrain disabled for this session", t);
            }
            s.disableRenderer();
        }
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut e) {
        close();
        failedFor = null;
    }

    @SubscribeEvent
    public static void onChunkLoad(ChunkEvent.Load e) {
        scan(e);
    }

    @SubscribeEvent
    public static void onChunkUnload(ChunkEvent.Unload e) {
        scan(e); // last look at the chunk before it disappears (captures edits)
    }

    private static void scan(ChunkEvent e) {
        FarSession s = session;
        if (s == null || !e.getLevel().isClientSide()) return;
        if (e.getLevel() != s.level || !(e.getChunk() instanceof LevelChunk chunk)) return;
        s.enqueue(chunk);
    }
}
