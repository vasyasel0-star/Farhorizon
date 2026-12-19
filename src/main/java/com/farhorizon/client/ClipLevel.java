package com.farhorizon.client;

import com.mojang.blaze3d.platform.GlStateManager;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL30;

import java.nio.FloatBuffer;

/**
 * One LOD level of the clipmap: a res x res RGBA32F texture (rgb = color, a = surface height) used as a
 * toroidal buffer. Texel of absolute cell (cx, cz) is (cx mod res, cz mod res). Render thread only.
 */
public final class ClipLevel {
    public final int index, cell, res, texId;
    private final FloatBuffer data;
    private final boolean[] dirty;
    private int cursor;

    public ClipLevel(int index, int res) {
        this.index = index;
        this.cell = 4 << index;
        this.res = res;
        this.data = BufferUtils.createFloatBuffer(res * res * 4);
        this.dirty = new boolean[res];
        for (int i = 0; i < res * res; i++) data.put(i * 4 + 3, TerrainWorker.UNKNOWN);

        this.texId = GL11.glGenTextures();
        GlStateManager._activeTexture(GL13.GL_TEXTURE0);
        GlStateManager._bindTexture(texId);
        GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_RGBA32F, res, res, 0, GL11.GL_RGBA, GL11.GL_FLOAT, data);
    }

    public void apply(TerrainWorker.Update u) {
        int b = u.idx() * 4;
        data.put(b, u.r());
        data.put(b + 1, u.g());
        data.put(b + 2, u.b());
        data.put(b + 3, u.h());
        dirty[u.idx() / res] = true;
    }

    /** Uploads at most maxRows dirty rows (contiguous runs in one call). */
    public void upload(int maxRows) {
        int uploaded = 0, scanned = 0;
        boolean bound = false;
        while (scanned < res && uploaded < maxRows) {
            if (cursor >= res) cursor = 0;
            if (!dirty[cursor]) {
                cursor++;
                scanned++;
                continue;
            }
            if (!bound) {
                GlStateManager._activeTexture(GL13.GL_TEXTURE0);
                GlStateManager._bindTexture(texId);
                GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
                GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
                GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);
                GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
                bound = true;
            }
            int start = cursor, n = 0;
            while (cursor < res && dirty[cursor] && uploaded + n < maxRows) {
                dirty[cursor] = false;
                cursor++;
                n++;
            }
            data.limit((start + n) * res * 4);
            data.position(start * res * 4);
            GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, start, res, n, GL11.GL_RGBA, GL11.GL_FLOAT, data);
            data.clear();
            uploaded += n;
            scanned += n;
        }
    }

    public void delete() {
        GL11.glDeleteTextures(texId);
    }
}
