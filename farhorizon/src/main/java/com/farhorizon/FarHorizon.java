package com.farhorizon;

import com.farhorizon.client.FarClientInit;
import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.config.ModConfigEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLEnvironment;
import org.slf4j.Logger;

@Mod(FarHorizon.MOD_ID)
public class FarHorizon {
    public static final String MOD_ID = "farhorizon";
    public static final Logger LOGGER = LogUtils.getLogger();

    public FarHorizon(FMLJavaModLoadingContext context) {
        IEventBus modBus = context.getModEventBus();
        context.registerConfig(ModConfig.Type.CLIENT, FarConfig.SPEC);
        modBus.addListener((ModConfigEvent.Loading e) -> FarConfig.onConfig(e));
        modBus.addListener((ModConfigEvent.Reloading e) -> FarConfig.onConfig(e));

        if (FMLEnvironment.dist == Dist.CLIENT) {
            FarClientInit.init();
        }
    }
}
