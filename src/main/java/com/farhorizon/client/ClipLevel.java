package com.farhorizon.client;

import com.mojang.blaze3d.platform.GlStateManager;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL30;

import java.nio.FloatBuffer;
import java.util.Arrays;

/**
 * One LOD level of the clipmap: a res x res RGBA32F texture (r = top color, g = wall color,
 * b = water depth + wrap tags, a = surface height) used as a toroidal buffer. Render thread only.
 * Dirty data is tracked as an x-interval per row, so a one-cell-wide strip (moving along X) is uploaded as a
 * thin rectangle instead of whole rows.
 */
public final class ClipLevel {
    public final int index, cell, res, texId;
    private final FloatBuffer data;
    private final int[] dMin, dMax;
    private int cursor;

    public ClipLevel(int index, int res) {
        this.index = index;
        this.cell = 1 << index;
        this.res = res;
        this.data = BufferUtils.createFloatBuffer(res * res * 4);
        this.dMin = new int[res];
        this.dMax = new int[res];
        Arrays.fill(dMin, res);
        Arrays.fill(dMax, -1);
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

    public void set(int idx, float r, float g, float b, float h) {
        int o = idx * 4;
        data.put(o, r);
        data.put(o + 1, g);
        data.put(o + 2, b);
        data.put(o + 3, h);
        int row = idx / res, col = idx - row * res;
        if (col < dMin[row]) dMin[row] = col;
        if (col > dMax[row]) dMax[row] = col;
    }

    /**
     * Uploads dirty rectangles, at most about maxTexels texels. Adjacent dirty rows are merged into one call.
     * @return texels uploaded
     */
    public int upload(int maxTexels) {
        int budget = maxTexels, scanned = 0;
        boolean bound = false;
        while (scanned < res && budget > 0) {
            if (cursor >= res) cursor = 0;
            if (dMin[cursor] > dMax[cursor]) {
                cursor++;
                scanned++;
                continue;
            }
            if (!bound) {
                GlStateManager._activeTexture(GL13.GL_TEXTURE0);
                GlStateManager._bindTexture(texId);
                GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, res);
                GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
                GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
                bound = true;
            }
            int start = cursor, x0 = dMin[cursor], x1 = dMax[cursor], n = 1;
            dMin[cursor] = res;
            dMax[cursor] = -1;
            cursor++;
            while (cursor < res && dMin[cursor] <= dMax[cursor]) {
                int nx0 = Math.min(x0, dMin[cursor]), nx1 = Math.max(x1, dMax[cursor]);
                if ((long) (nx1 - nx0 + 1) * (n + 1) > budget) break;
                x0 = nx0;
                x1 = nx1;
                n++;
                dMin[cursor] = res;
                dMax[cursor] = -1;
                cursor++;
            }
            int w = x1 - x0 + 1;
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, x0);
            data.limit((start + n) * res * 4);
            data.position(start * res * 4);
            GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, x0, start, w, n, GL11.GL_RGBA, GL11.GL_FLOAT, data);
            data.clear();
            budget -= w * n;
            scanned += n;
        }
        if (bound) {
            GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);
        }
        return maxTexels - budget;
    }

    public void delete() {
        GL11.glDeleteTextures(texId);
    }
}
