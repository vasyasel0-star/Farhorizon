package com.farhorizon.client;

import com.mojang.blaze3d.platform.GlStateManager;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.ChunkPos;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL30;

import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Which chunks around the player are already covered by real (vanilla) terrain. The LOD hides itself only there.
 * Everywhere else (chunks not loaded yet, fast flight, teleport, join) the LOD stays visible - so there is no more
 * empty sky between the vanilla chunks and the horizon.
 * A chunk counts as covered only some ticks after it appeared, which gives the mesher time to build it.
 * Stored as a 128x128 torus of bytes (chunk coordinate & 127), uploaded as a GL_R8 texture.
 */
public final class CoverMask {
    public static final int S = 128;

    private final int texId;
    private final byte[] cpu = new byte[S * S];
    private final long[] key = new long[S * S];
    private final int[] seen = new int[S * S];
    private final ByteBuffer buf = BufferUtils.createByteBuffer(S * S);
    private boolean dirty = true;
    private int camChunkX, camChunkZ, trusted = -1;

    public CoverMask() {
        Arrays.fill(key, Long.MIN_VALUE);
        texId = GL11.glGenTextures();
        GlStateManager._activeTexture(GL13.GL_TEXTURE0);
        GlStateManager._bindTexture(texId);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_R8, S, S, 0, GL11.GL_RED, GL11.GL_UNSIGNED_BYTE, buf);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
    }

    public int texId() {
        return texId;
    }

    /** Half-size (in chunks, around the camera chunk) of the area the mask is valid for. */
    public int trusted() {
        return trusted;
    }

    public int camChunkX() {
        return camChunkX;
    }

    public int camChunkZ() {
        return camChunkZ;
    }

    /** Client tick. limit = max chebyshev chunk distance that may count as covered (render distance minus overlap). */
    public void update(ClientLevel level, int pcx, int pcz, int limit, int delayTicks, int tick) {
        camChunkX = pcx;
        camChunkZ = pcz;
        int r = Math.max(0, Math.min(limit + 1, S / 2 - 2));
        trusted = r;
        for (int dz = -r; dz <= r; dz++) {
            for (int dx = -r; dx <= r; dx++) {
                int cx = pcx + dx, cz = pcz + dz;
                int i = ((cz & (S - 1)) << 7) | (cx & (S - 1));
                byte val = 0;
                if (Math.max(Math.abs(dx), Math.abs(dz)) <= limit && level.getChunkSource().hasChunk(cx, cz)) {
                    long k = ChunkPos.asLong(cx, cz);
                    if (key[i] != k) {
                        key[i] = k;
                        seen[i] = tick;
                    }
                    if (tick - seen[i] >= delayTicks) val = (byte) 255;
                } else {
                    key[i] = Long.MIN_VALUE;
                }
                if (cpu[i] != val) {
                    cpu[i] = val;
                    buf.put(i, val);
                    dirty = true;
                }
            }
        }
    }

    public boolean covered(int cx, int cz) {
        if (Math.abs(cx - camChunkX) > trusted || Math.abs(cz - camChunkZ) > trusted) return false;
        return cpu[((cz & (S - 1)) << 7) | (cx & (S - 1))] != 0;
    }

    /** Render thread. */
    public void upload() {
        if (!dirty) return;
        dirty = false;
        GlStateManager._activeTexture(GL13.GL_TEXTURE0);
        GlStateManager._bindTexture(texId);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
        GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
        buf.clear();
        GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, S, S, GL11.GL_RED, GL11.GL_UNSIGNED_BYTE, buf);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
    }

    public void delete() {
        GL11.glDeleteTextures(texId);
    }
}
