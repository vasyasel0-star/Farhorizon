package com.farhorizon.client;

import net.minecraftforge.fml.ModList;

import java.lang.reflect.Method;

/**
 * Talks to the Oculus / Iris API through reflection, so Far Horizon has no compile-time dependency on them.
 * Both package names are tried (older Oculus builds use net.coderbot.iris, newer ones net.irisshaders.iris).
 */
public final class ShaderCompat {
    private static boolean inited, modPresent;
    private static Object api;
    private static Method inUse, shadowPass;

    private ShaderCompat() {}

    private static synchronized void init() {
        if (inited) return;
        inited = true;
        ModList ml = ModList.get();
        modPresent = ml != null && (ml.isLoaded("oculus") || ml.isLoaded("iris"));
        if (!modPresent) return;
        for (String cn : new String[]{"net.irisshaders.iris.api.v0.IrisApi", "net.coderbot.iris.api.v0.IrisApi"}) {
            try {
                Class<?> c = Class.forName(cn, false, ShaderCompat.class.getClassLoader());
                Object instance = c.getMethod("getInstance").invoke(null);
                Method m = c.getMethod("isShaderPackInUse");
                Method sp = null;
                try {
                    sp = c.getMethod("isRenderingShadowPass");
                } catch (NoSuchMethodException ignored) {
                    // very old API: no shadow pass query
                }
                api = instance;
                inUse = m;
                shadowPass = sp;
                return;
            } catch (Throwable ignored) {
                // try the next package name
            }
        }
    }

    /** True while a shader pack is active. If Oculus/Iris is present but its API can't be read, assume a pack is on. */
    public static boolean packInUse() {
        if (!inited) init();
        if (!modPresent) return false;
        if (api == null || inUse == null) return true;
        try {
            return (Boolean) inUse.invoke(api);
        } catch (Throwable t) {
            return true;
        }
    }

    /** True while the shader pack renders its shadow map (we must not draw the far terrain there). */
    public static boolean shadowPass() {
        if (!inited) init();
        if (api == null || shadowPass == null) return false;
        try {
            return (Boolean) shadowPass.invoke(api);
        } catch (Throwable t) {
            return false;
        }
    }
}
