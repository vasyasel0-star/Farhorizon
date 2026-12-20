package com.farhorizon.client;

/** Shared state of the "preload LOD" mode (set by the config screen, read by the loader threads and the HUD). */
public final class FarPreload {
    private FarPreload() {}

    /** True while the player pressed "Preload LOD": loader threads run at full speed. */
    public static volatile boolean turbo;
    /** Terrain generated from the world seed: 0..1 for the current cycle, and whether the cycle has finished. */
    public static volatile float genProgress;
    public static volatile boolean genDone;
    /** Chunks from the save still waiting to be read. */
    public static volatile int saveQueue;
    /** True if this session can preload at all (singleplayer). */
    public static volatile boolean available;
    /** Blocks around the player that real (vanilla) chunks cover; the generator skips that area. */
    public static volatile int vanillaRadiusBlocks = 192;
    public static volatile long doneAtMillis;

    public static void reset() {
        turbo = false;
        genProgress = 0f;
        genDone = false;
        saveQueue = 0;
        available = false;
    }
}
