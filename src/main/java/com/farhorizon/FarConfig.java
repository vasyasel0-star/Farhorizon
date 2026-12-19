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
    public static final ForgeConfigSpec.IntValue LOD_BASE_RADIUS;
    public static final ForgeConfigSpec.BooleanValue FRUSTUM_CULLING;
    public static final ForgeConfigSpec.IntValue HEIGHT_BIAS;
    public static final ForgeConfigSpec.IntValue FOG_START;
    public static final ForgeConfigSpec.IntValue VANILLA_OVERLAP;
    public static final ForgeConfigSpec.BooleanValue READ_SAVED_CHUNKS;
    public static final ForgeConfigSpec.BooleanValue DISK_CACHE;
    public static final ForgeConfigSpec.IntValue SAMPLES_PER_PASS;
    public static final ForgeConfigSpec.IntValue UPLOAD_ROWS;
    public static final ForgeConfigSpec.BooleanValue SHADER_COMPAT;
    public static final ForgeConfigSpec.BooleanValue ENTITY_CULLING;
    public static final ForgeConfigSpec.IntValue ENTITY_CULL_RANGE;
    public static final ForgeConfigSpec.IntValue ENTITY_CULL_INTERVAL;
    public static final ForgeConfigSpec.BooleanValue FILL_GAPS;
    public static final ForgeConfigSpec.IntValue BLOCKY_LEVELS;
    public static final ForgeConfigSpec.BooleanValue DEPTH_COMPRESS;
    public static final ForgeConfigSpec.IntValue SCAN_BUDGET_MS;
    public static final ForgeConfigSpec.IntValue SAVE_READS_PER_SEC;

    static {
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();
        ENABLED = b.comment("Master switch for the far terrain renderer (entity culling has its own switch).")
                .define("enabled", true);
        FAR_DISTANCE = b.comment("How far the LOD terrain is drawn, in chunks (16 blocks each).")
                .defineInRange("lodDistanceChunks", 64, 16, 256);
        LOD_BASE_RADIUS = b.comment("Radius in blocks of the sharpest LOD band (1-block cells). Every next band doubles the radius "
                        + "and the cell size: 128 -> 1 block up to 128, 2 blocks up to 256, 4 blocks up to 512, 8 blocks up to 1024.")
                .defineInRange("lodBaseRadius", 128, 32, 256);
        GRID_SIZE = b.comment("Clipmap texture size per LOD level (rounded to a multiple of 32). Bigger = sharper, more VRAM/CPU.")
                .defineInRange("gridSize", 512, 128, 512);
        FRUSTUM_CULLING = b.comment("Skip terrain tiles outside the camera view / inside the vanilla area / beyond far distance.")
                .define("frustumCulling", true);
        HEIGHT_BIAS = b.comment("Blocks LOD terrain is sunk per level to avoid z-fighting with vanilla chunks and coarser levels.")
                .defineInRange("heightBias", 2, 0, 8);
        FOG_START = b.comment("Percent of far distance where LOD fog starts (blends the edge into the sky).")
                .defineInRange("fogStartPercent", 70, 0, 95);
        VANILLA_OVERLAP = b.comment("Chunks of LOD terrain hidden under vanilla chunks (prevents gaps at the border).")
                .defineInRange("vanillaOverlapChunks", 1, 0, 4);
        READ_SAVED_CHUNKS = b.comment("Singleplayer only: read the real terrain of unloaded chunks from the world save (no chunk loading, no generation).")
                .define("readSavedChunks", true);
        DISK_CACHE = b.comment("Store scanned terrain on disk (.minecraft/farhorizon/...) so distant land is visible immediately next time.")
                .define("diskCache", true);
        SAMPLES_PER_PASS = b.comment("Terrain samples computed per 25 ms worker pass. Lower = less CPU, slower fill of the horizon.")
                .defineInRange("samplesPerPass", 4000, 500, 40000);
        UPLOAD_ROWS = b.comment("GPU upload budget per frame: this many rows-worth of texels per level (strips are uploaded as small rectangles).")
                .defineInRange("uploadRowsPerFrame", 64, 8, 256);
        SHADER_COMPAT = b.comment("Draw the far terrain while a shader pack (Oculus/Iris) is active, into the pack's G-buffer.",
                        "The look depends on the pack. If it looks wrong, turn this off: far terrain is then disabled while a pack is on.")
                .define("shaderCompat", true);
        ENTITY_CULLING = b.comment("Skip rendering of living entities that are hidden behind solid blocks (like the Entity Culling mod).")
                .define("entityCulling", true);
        ENTITY_CULL_RANGE = b.comment("Entities farther than this (blocks) are never occlusion-tested and render normally.")
                .defineInRange("entityCullRange", 64, 16, 128);
        ENTITY_CULL_INTERVAL = b.comment("How often (ticks) an entity's visibility is re-checked. Lower = less pop-in, more CPU.")
                .defineInRange("entityCullInterval", 3, 1, 20);
        FILL_GAPS = b.comment("Show LOD terrain wherever vanilla chunks are not built yet (fast flight, teleport, join) instead of empty sky.")
                .define("fillGaps", true);
        BLOCKY_LEVELS = b.comment("How many of the nearest LOD levels are drawn as real block columns (flat tops + vertical walls, like normal blocks). "
                        + "Level 0 = 1 block cells, level 1 = 2 blocks, level 2 = 4 blocks... Further levels stay smooth. 0 = everything smooth.")
                .defineInRange("blockyLevelCount", 4, 0, 8);
        DEPTH_COMPRESS = b.comment("Shader packs: squeeze the LOD distance written to the depth buffer into the range the pack still renders "
                        + "(prevents the pack's fog/blur from erasing distant LOD). Turn off if shadows/fog look wrong.")
                .define("shaderDepthCompress", true);
        SCAN_BUDGET_MS = b.comment("Max milliseconds per tick the main thread spends scanning loaded chunks into the LOD store.")
                .defineInRange("scanBudgetMs", 2, 1, 10);
        SAVE_READS_PER_SEC = b.comment("Singleplayer: max chunks per second read from the save for LOD. Lower = less IO competition with chunk loading.")
                .defineInRange("saveReadsPerSec", 150, 10, 1000);
        SPEC = b.build();
    }

    // baked values (safe defaults before the config is loaded)
    public static volatile boolean enabled = true, frustumCulling = true, readSavedChunks = true, diskCache = true,
            shaderCompat = true, entityCulling = true, fillGaps = true, shaderDepthCompress = true;
    public static volatile int farDistance = 64, lodBaseRadius = 128, gridSize = 256, heightBias = 2, fogStart = 70,
            vanillaOverlap = 1, samplesPerPass = 4000, uploadRows = 64, entityCullRange = 64, entityCullInterval = 3,
            scanBudgetMs = 2, saveReadsPerSec = 150, blockyLevels = 4;

    private FarConfig() {}

    public static void onConfig(ModConfigEvent e) {
        if (e.getConfig().getSpec() == SPEC) bake();
    }

    public static void bake() {
        try {
            enabled = ENABLED.get();
            farDistance = FAR_DISTANCE.get();
            lodBaseRadius = LOD_BASE_RADIUS.get();
            gridSize = GRID_SIZE.get();
            frustumCulling = FRUSTUM_CULLING.get();
            heightBias = HEIGHT_BIAS.get();
            fogStart = FOG_START.get();
            vanillaOverlap = VANILLA_OVERLAP.get();
            readSavedChunks = READ_SAVED_CHUNKS.get();
            diskCache = DISK_CACHE.get();
            samplesPerPass = SAMPLES_PER_PASS.get();
            uploadRows = UPLOAD_ROWS.get();
            shaderCompat = SHADER_COMPAT.get();
            entityCulling = ENTITY_CULLING.get();
            entityCullRange = ENTITY_CULL_RANGE.get();
            entityCullInterval = ENTITY_CULL_INTERVAL.get();
            fillGaps = FILL_GAPS.get();
            blockyLevels = BLOCKY_LEVELS.get();
            shaderDepthCompress = DEPTH_COMPRESS.get();
            scanBudgetMs = SCAN_BUDGET_MS.get();
            saveReadsPerSec = SAVE_READS_PER_SEC.get();
        } catch (IllegalStateException notLoadedYet) {
            // keep defaults
        }
    }

    /** Grid resolution rounded to a multiple of 32 in [128, 512]. */
    public static int gridRes() {
        int r = Math.round(gridSize / 32f) * 32;
        return Math.max(128, Math.min(512, r));
    }

    /** Radius (blocks) of the sharpest band, limited so the clipmap window keeps a loading margin around it. */
    public static int lodBase(int res) {
        return Math.max(16, Math.min(lodBaseRadius, res / 2 - 32));
    }

    /**
     * Number of LOD levels. Level i has cells of (1 << i) blocks and is drawn up to lodBase << i blocks from the
     * camera (128 / 256 / 512 / 1024 ...), so we need enough levels to reach the far distance.
     */
    public static int levelCount(int res) {
        long need = farDistance * 16L;
        long base = lodBase(res);
        int l = 1;
        while (l < 8 && (base << (l - 1)) < need) l++;
        return l;
    }

    /** Outer edge (chebyshev distance in blocks) up to which level li is drawn. The last level reaches the far distance. */
    public static float lodOuter(int li, int count, int res) {
        return li >= count - 1 ? 1.0e9f : (float) ((long) lodBase(res) << li);
    }
}
