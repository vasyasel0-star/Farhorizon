package com.farhorizon;

import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.event.config.ModConfigEvent;

/**
 * Client config: config/farhorizon-client.toml. Also editable in-game: Mods -> Far Horizon -> Config.
 * Worker/render threads read the volatile "baked" fields below, never the ForgeConfigSpec values directly.
 */
public final class FarConfig {
    public static final ForgeConfigSpec SPEC;
    public static final ForgeConfigSpec.BooleanValue ENABLED;
    public static final ForgeConfigSpec.IntValue FAR_DISTANCE;
    public static final ForgeConfigSpec.IntValue GRID_SIZE;
    public static final ForgeConfigSpec.BooleanValue FRUSTUM_CULLING;
    public static final ForgeConfigSpec.IntValue HEIGHT_BIAS;
    public static final ForgeConfigSpec.IntValue FOG_START;
    public static final ForgeConfigSpec.IntValue VANILLA_OVERLAP;
    public static final ForgeConfigSpec.BooleanValue GENERATE_UNLOADED;
    public static final ForgeConfigSpec.BooleanValue DISK_CACHE;
    public static final ForgeConfigSpec.IntValue SAMPLES_PER_PASS;
    public static final ForgeConfigSpec.IntValue UPLOAD_ROWS;
    public static final ForgeConfigSpec.BooleanValue SHADER_COMPAT;
    public static final ForgeConfigSpec.BooleanValue ENTITY_CULLING;
    public static final ForgeConfigSpec.IntValue ENTITY_CULL_RANGE;
    public static final ForgeConfigSpec.IntValue ENTITY_CULL_INTERVAL;

    static {
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();
        ENABLED = b.comment("Master switch for the far terrain renderer (entity culling has its own switch).")
                .define("enabled", true);
        FAR_DISTANCE = b.comment("How far the LOD terrain is drawn, in chunks (16 blocks each).")
                .defineInRange("farDistanceChunks", 160, 32, 512);
        GRID_SIZE = b.comment("Clipmap texture size per LOD level (rounded to a multiple of 32). Bigger = sharper, more VRAM/CPU.")
                .defineInRange("gridSize", 256, 128, 512);
        FRUSTUM_CULLING = b.comment("Skip terrain tiles outside the camera view / inside the vanilla area / beyond far distance.")
                .define("frustumCulling", true);
        HEIGHT_BIAS = b.comment("Blocks LOD terrain is sunk per level to avoid z-fighting with vanilla chunks and coarser levels.")
                .defineInRange("heightBias", 2, 0, 8);
        FOG_START = b.comment("Percent of far distance where LOD fog starts (blends the edge into the sky).")
                .defineInRange("fogStartPercent", 70, 0, 95);
        VANILLA_OVERLAP = b.comment("Chunks of LOD terrain hidden under vanilla chunks (prevents gaps at the border).")
                .defineInRange("vanillaOverlapChunks", 1, 0, 4);
        GENERATE_UNLOADED = b.comment("Singleplayer only: sample the world generator for terrain that was never loaded (no chunk generation).")
                .define("generateUnloaded", true);
        DISK_CACHE = b.comment("Store scanned terrain on disk (.minecraft/farhorizon/...) so distant land is visible immediately next time.")
                .define("diskCache", true);
        SAMPLES_PER_PASS = b.comment("Terrain samples computed per 25 ms worker pass. Lower = less CPU, slower fill of the horizon.")
                .defineInRange("samplesPerPass", 4000, 500, 40000);
        UPLOAD_ROWS = b.comment("Max texture rows uploaded to the GPU per level per frame.")
                .defineInRange("uploadRowsPerFrame", 48, 8, 256);
        SHADER_COMPAT = b.comment("Draw the far terrain while a shader pack (Oculus/Iris) is active, into the pack's G-buffer.",
                        "The look depends on the pack. If it looks wrong, turn this off: far terrain is then disabled while a pack is on.")
                .define("shaderCompat", true);
        ENTITY_CULLING = b.comment("Skip rendering of living entities that are hidden behind solid blocks (like the Entity Culling mod).")
                .define("entityCulling", true);
        ENTITY_CULL_RANGE = b.comment("Entities farther than this (blocks) are never occlusion-tested and render normally.")
                .defineInRange("entityCullRange", 64, 16, 128);
        ENTITY_CULL_INTERVAL = b.comment("How often (ticks) an entity's visibility is re-checked. Lower = less pop-in, more CPU.")
                .defineInRange("entityCullInterval", 3, 1, 20);
        SPEC = b.build();
    }

    // baked values (safe defaults before the config is loaded)
    public static volatile boolean enabled = true, frustumCulling = true, generateUnloaded = true, diskCache = true,
            shaderCompat = true, entityCulling = true;
    public static volatile int farDistance = 160, gridSize = 256, heightBias = 2, fogStart = 70,
            vanillaOverlap = 1, samplesPerPass = 4000, uploadRows = 48, entityCullRange = 64, entityCullInterval = 3;

    private FarConfig() {}

    public static void onConfig(ModConfigEvent e) {
        if (e.getConfig().getSpec() == SPEC) bake();
    }

    public static void bake() {
        try {
            enabled = ENABLED.get();
            farDistance = FAR_DISTANCE.get();
            gridSize = GRID_SIZE.get();
            frustumCulling = FRUSTUM_CULLING.get();
            heightBias = HEIGHT_BIAS.get();
            fogStart = FOG_START.get();
            vanillaOverlap = VANILLA_OVERLAP.get();
            generateUnloaded = GENERATE_UNLOADED.get();
            diskCache = DISK_CACHE.get();
            samplesPerPass = SAMPLES_PER_PASS.get();
            uploadRows = UPLOAD_ROWS.get();
            shaderCompat = SHADER_COMPAT.get();
            entityCulling = ENTITY_CULLING.get();
            entityCullRange = ENTITY_CULL_RANGE.get();
            entityCullInterval = ENTITY_CULL_INTERVAL.get();
        } catch (IllegalStateException notLoadedYet) {
            // keep defaults
        }
    }

    /** Grid resolution rounded to a multiple of 32 in [128, 512]. */
    public static int gridRes() {
        int r = Math.round(gridSize / 32f) * 32;
        return Math.max(128, Math.min(512, r));
    }

    /**
     * Number of LOD levels. Level i has cells of (4 << i) blocks and covers res * 2 << i blocks in each
     * direction from the camera (half extent), so we need enough levels to reach the far distance.
     */
    public static int levelCount(int res) {
        long need = farDistance * 16L;
        long half0 = res * 2L;
        int l = 1;
        while (l < 8 && (half0 << (l - 1)) < need) l++;
        return l;
    }
}
