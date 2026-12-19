package com.farhorizon.client;

import net.minecraftforge.client.ConfigScreenHandler;
import net.minecraftforge.fml.ModLoadingContext;

/** Client-only bootstrap; loaded only when running on the physical client. */
public final class FarClientInit {
    private FarClientInit() {}

    public static void init() {
        // Adds the "Config" button for this mod in the Mods list (main menu and pause menu).
        ModLoadingContext.get().registerExtensionPoint(
                ConfigScreenHandler.ConfigScreenFactory.class,
                () -> new ConfigScreenHandler.ConfigScreenFactory((mc, parent) -> new FarConfigScreen(parent)));
    }
}
