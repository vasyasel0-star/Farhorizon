package com.farhorizon.client;

import com.farhorizon.FarConfig;
import com.farhorizon.FarHorizon;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLivingEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Occlusion culling for living entities (same idea as the "Entity Culling" mod).
 *
 * Every few ticks, for each mob within range, rays are cast from the camera to a handful of points of its bounding
 * box through the loaded blocks. If every ray hits an opaque full block, the mob is marked hidden and its render
 * call is cancelled (model, layers, name tag), which saves most of the per-mob cost. Vanilla already skips mobs
 * outside the view cone; this adds the ones that are in view but behind walls, hills or the ground.
 *
 * All work happens on the client thread with a per-tick budget; frames only read the cached result.
 */
@Mod.EventBusSubscriber(modid = FarHorizon.MOD_ID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class EntityCulling {
    private static final class State {
        boolean hidden;
        long checkedAt;
    }

    private static final int MAX_CHECKS_PER_TICK = 96;
    private static final Int2ObjectOpenHashMap<State> STATES = new Int2ObjectOpenHashMap<>();
    private static final BlockPos.MutableBlockPos POS = new BlockPos.MutableBlockPos();
    private static long tickCounter;
    private static ClientLevel lastLevel;

    private EntityCulling() {}

    @SubscribeEvent
    public static void onTick(TickEvent.ClientTickEvent e) {
        if (e.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getInstance();
        ClientLevel lvl = mc.level;
        if (!FarConfig.entityCulling || lvl == null || mc.player == null || mc.player.isSpectator()) {
            if (!STATES.isEmpty()) STATES.clear();
            lastLevel = null;
            return;
        }
        if (lvl != lastLevel) {
            STATES.clear();
            lastLevel = lvl;
        }
        Camera cam = mc.gameRenderer.getMainCamera();
        if (!cam.isInitialized()) return;
        tickCounter++;

        Vec3 c = cam.getPosition();
        double range = FarConfig.entityCullRange;
        double range2 = range * range;
        int interval = FarConfig.entityCullInterval;
        int budget = MAX_CHECKS_PER_TICK;

        try {
            for (Entity en : lvl.entitiesForRendering()) {
                if (!(en instanceof LivingEntity)) continue;
                int id = en.getId();
                if (!eligible(mc, en, c, range2)) {
                    STATES.remove(id);
                    continue;
                }
                State st = STATES.get(id);
                if (st != null && tickCounter - st.checkedAt < interval) continue;
                if (budget <= 0) continue; // stale results expire on their own and the mob is simply drawn
                budget--;
                if (st == null) {
                    st = new State();
                    STATES.put(id, st);
                }
                st.hidden = !visible(lvl, c, en.getBoundingBox());
                st.checkedAt = tickCounter;
            }
        } catch (RuntimeException ex) {
            // never let culling break the tick; drop all results so everything renders normally
            STATES.clear();
        }

        if (tickCounter % 200 == 0) {
            final long now = tickCounter;
            STATES.values().removeIf(s -> now - s.checkedAt > 100);
        }
    }

    @SubscribeEvent
    @SuppressWarnings("rawtypes")
    public static void onRenderLiving(RenderLivingEvent.Pre event) {
        if (!FarConfig.entityCulling) return;
        State st = STATES.get(event.getEntity().getId());
        if (st == null || !st.hidden) return;
        if (tickCounter - st.checkedAt > FarConfig.entityCullInterval * 3L + 5L) return; // result too old
        if (ShaderCompat.shadowPass()) return; // hidden mobs can still cast shadows into the visible area
        event.setCanceled(true);
    }

    private static boolean eligible(Minecraft mc, Entity en, Vec3 cam, double range2) {
        if (en == mc.player || en == mc.getCameraEntity()) return false;
        if (en.isPassenger() || en.isVehicle()) return false;
        if (en.isCurrentlyGlowing()) return false; // glowing is meant to be seen through walls
        double d2 = en.distanceToSqr(cam);
        if (d2 < 9.0 || d2 > range2) return false;
        AABB bb = en.getBoundingBox();
        double big = Math.max(bb.getXsize(), Math.max(bb.getYsize(), bb.getZsize()));
        return big <= 6.0; // huge mobs (dragon, giants) are never hidden
    }

    /** True if at least one ray from the camera to the box reaches it without crossing an opaque block. */
    private static boolean visible(ClientLevel lvl, Vec3 c, AABB bb) {
        double w = bb.getXsize(), h = bb.getYsize(), d = bb.getZsize();
        double cx = (bb.minX + bb.maxX) * 0.5, cy = (bb.minY + bb.maxY) * 0.5, cz = (bb.minZ + bb.maxZ) * 0.5;
        if (!blocked(lvl, c.x, c.y, c.z, cx, cy, cz)) return true;
        double x0 = bb.minX + w * 0.1, x1 = bb.maxX - w * 0.1;
        double y0 = bb.minY + h * 0.1, y1 = bb.maxY - h * 0.1;
        double z0 = bb.minZ + d * 0.1, z1 = bb.maxZ - d * 0.1;
        for (int i = 0; i < 8; i++) {
            double x = (i & 1) == 0 ? x0 : x1;
            double y = (i & 2) == 0 ? y0 : y1;
            double z = (i & 4) == 0 ? z0 : z1;
            if (!blocked(lvl, c.x, c.y, c.z, x, y, z)) return true;
        }
        return false;
    }

    /**
     * Voxel walk (Amanatides-Woo) from o to t. The start voxel and the target voxel are not tested, so a camera
     * inside a block or a mob standing in one does not hide itself.
     */
    private static boolean blocked(ClientLevel lvl, double ox, double oy, double oz, double tx, double ty, double tz) {
        int x = floor(ox), y = floor(oy), z = floor(oz);
        int ex = floor(tx), ey = floor(ty), ez = floor(tz);
        double dx = tx - ox, dy = ty - oy, dz = tz - oz;
        int sx = dx > 0 ? 1 : (dx < 0 ? -1 : 0);
        int sy = dy > 0 ? 1 : (dy < 0 ? -1 : 0);
        int sz = dz > 0 ? 1 : (dz < 0 ? -1 : 0);
        final double inf = Double.POSITIVE_INFINITY;
        double tDx = sx != 0 ? Math.abs(1.0 / dx) : inf;
        double tDy = sy != 0 ? Math.abs(1.0 / dy) : inf;
        double tDz = sz != 0 ? Math.abs(1.0 / dz) : inf;
        double tMx = sx > 0 ? (x + 1 - ox) / dx : (sx < 0 ? (ox - x) / -dx : inf);
        double tMy = sy > 0 ? (y + 1 - oy) / dy : (sy < 0 ? (oy - y) / -dy : inf);
        double tMz = sz > 0 ? (z + 1 - oz) / dz : (sz < 0 ? (oz - z) / -dz : inf);

        int limit = Math.abs(ex - x) + Math.abs(ey - y) + Math.abs(ez - z) + 3;
        for (int i = 0; i < limit; i++) {
            if (tMx <= tMy && tMx <= tMz) {
                x += sx;
                tMx += tDx;
            } else if (tMy <= tMz) {
                y += sy;
                tMy += tDy;
            } else {
                z += sz;
                tMz += tDz;
            }
            if (x == ex && y == ey && z == ez) return false; // reached the target voxel
            BlockState bs = lvl.getBlockState(POS.set(x, y, z));
            if (bs.canOcclude() && bs.isSolidRender(lvl, POS)) return true;
        }
        return false;
    }

    private static int floor(double v) {
        int i = (int) v;
        return v < i ? i - 1 : i;
    }
}
