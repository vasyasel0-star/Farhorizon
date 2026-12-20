package com.farhorizon.client;

import com.farhorizon.FarConfig;

/**
 * Keeps background LOD work from hurting the game. Two limits multiply:
 *  - cpuPercent: every background worker is busy at most this share of the time (it sleeps in proportion to the work it did);
 *  - adaptive scale: if the frame rate falls clearly below the recent best, the scale shrinks until it recovers.
 * "Preload LOD" (turbo) lifts both limits.
 */
public final class LoadGovernor {
    private LoadGovernor() {}

    /** 0.1 .. 1, written by the client thread, read by workers. */
    public static volatile float scale = 1f;
    private static long lastFrame, lastCheck;
    private static double emaMs = 16.7, refFps;

    /** Render thread, once per frame. */
    public static void frame() {
        long now = System.nanoTime();
        if (lastFrame != 0L) {
            double ms = (now - lastFrame) / 1.0e6;
            if (ms < 500.0) emaMs += (ms - emaMs) * 0.05;
        }
        lastFrame = now;
    }

    /** Client tick. */
    public static void update() {
        long now = System.currentTimeMillis();
        if (now - lastCheck < 250L) return;
        lastCheck = now;
        if (FarPreload.turbo || !FarConfig.adaptiveLoad) {
            scale = 1f;
            return;
        }
        double fps = 1000.0 / Math.max(1.0, emaMs);
        refFps = Math.max(fps, refFps * 0.99); // best recent frame rate, forgotten slowly
        if (fps < refFps * 0.85 || fps < 30.0) scale = Math.max(0.1f, scale * 0.7f);
        else if (fps > refFps * 0.93) scale = Math.min(1f, scale + 0.05f);
    }

    public static float duty() {
        if (FarPreload.turbo) return 1f;
        return Math.max(0.05f, Math.min(1f, FarConfig.cpuPercent / 100f) * scale);
    }

    /** Called by a worker after it spent busyNanos working: sleeps so the worker's duty cycle stays at duty(). */
    public static void pace(long busyNanos) throws InterruptedException {
        float d = duty();
        if (d >= 0.99f) return;
        long sleep = (long) (busyNanos * (1.0 / d - 1.0));
        if (sleep < 300_000L) return;
        sleep = Math.min(sleep, 250_000_000L);
        Thread.sleep(sleep / 1_000_000L, (int) (sleep % 1_000_000L));
    }
}
