package com.farhorizon.client;

import com.farhorizon.FarConfig;
import com.farhorizon.FarHorizon;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.level.material.FogType;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/** Removes the terrain fog at the edge of the vanilla render distance while the LOD is active. */
@Mod.EventBusSubscriber(modid = FarHorizon.MOD_ID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FogControl {
    private FogControl() {}

    public static boolean active() {
        return FarConfig.enabled && FarConfig.disableFog && FarClient.session() != null;
    }

    @SubscribeEvent
    public static void onFog(ViewportEvent.RenderFog e) {
        if (!active() || e.getMode() != FogRenderer.FogMode.FOG_TERRAIN || e.getType() != FogType.NONE) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.level.dimensionType().hasCeiling()) return; // Nether keeps its fog
        if (mc.player.hasEffect(MobEffects.BLINDNESS) || mc.player.hasEffect(MobEffects.DARKNESS)) return;
        float far = 120000f;
        e.setNearPlaneDistance(far * 0.98f);
        e.setFarPlaneDistance(far);
        e.setCanceled(true);
    }
}
