package com.farhorizon.client;

import com.farhorizon.FarHorizon;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

import java.nio.ByteBuffer;

/**
 * Shader-pack mode: the LOD is drawn into our OWN framebuffer (color + depth) and laid over the finished picture after
 * the pack has done all its post-processing. The pack therefore never blurs, fogs, reprojects or "copies" the LOD.
 * The far edge fades out through alpha, so it dissolves into the pack's own sky instead of a mismatching fog color.
 * Occlusion against the real world is done in the LOD shader by sampling the pack's depth texture.
 */
public final class LodOverlay {
    private int fbo, colorTex, depthTex, w, h, prog, vao;
    private boolean failed;
    public boolean pending;
    private int prevFbo;
    private final int[] prevVp = new int[4];
    private final float[] prevClear = new float[4];

    private static final String VS = """
            #version 150
            out vec2 uv;
            void main() {
                vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
                uv = p;
                gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
            }
            """;
    private static final String FS = """
            #version 150
            in vec2 uv;
            uniform sampler2D uTex;
            out vec4 o;
            void main() {
                vec4 c = texture(uTex, uv);
                if (c.a <= 0.004) discard;
                o = c;
            }
            """;

    public boolean isUsable() {
        return !failed;
    }

    private void alloc(int width, int height) {
        free();
        w = width;
        h = height;
        int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int prevFb = GL11.glGetInteger(GL30.GL_FRAMEBUFFER_BINDING);

        colorTex = GL11.glGenTextures();
        GlStateManager._activeTexture(GL13.GL_TEXTURE0);
        GlStateManager._bindTexture(colorTex);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL13.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL13.GL_CLAMP_TO_EDGE);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, w, h, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);

        depthTex = GL11.glGenTextures();
        GlStateManager._bindTexture(depthTex);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL14.GL_DEPTH_COMPONENT24, w, h, 0, GL11.GL_DEPTH_COMPONENT, GL11.GL_UNSIGNED_INT, (ByteBuffer) null);

        fbo = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbo);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, colorTex, 0);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D, depthTex, 0);
        int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, prevFb);
        GlStateManager._bindTexture(prevTex);
        if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
            FarHorizon.LOGGER.error("Far Horizon: overlay framebuffer incomplete (0x{}), falling back to in-pack drawing", Integer.toHexString(status));
            failed = true;
            free();
        }
    }

    /** Binds the overlay framebuffer, clears it and sets the viewport. @return false if overlay mode cannot be used. */
    public boolean begin(int width, int height) {
        if (failed || width <= 0 || height <= 0) return false;
        try {
            if (fbo == 0 || width != w || height != h) alloc(width, height);
        } catch (Throwable t) {
            FarHorizon.LOGGER.error("Far Horizon: cannot create overlay framebuffer", t);
            failed = true;
            free();
            return false;
        }
        if (failed || fbo == 0) return false;
        prevFbo = GL11.glGetInteger(GL30.GL_FRAMEBUFFER_BINDING);
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, prevVp);
        GL11.glGetFloatv(GL11.GL_COLOR_CLEAR_VALUE, prevClear);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbo);
        GL11.glViewport(0, 0, w, h);
        RenderSystem.colorMask(true, true, true, true);
        RenderSystem.depthMask(true);
        GL11.glClearColor(0f, 0f, 0f, 0f);
        GL11.glClearDepth(1.0);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
        return true;
    }

    /** Restores the framebuffer that was bound before begin(); the picture is composited later. */
    public void end() {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, prevFbo);
        GL11.glViewport(prevVp[0], prevVp[1], prevVp[2], prevVp[3]);
        GL11.glClearColor(prevClear[0], prevClear[1], prevClear[2], prevClear[3]);
        pending = true;
    }

    private void ensureProgram() {
        if (prog != 0) return;
        int vs = compile(GL20.GL_VERTEX_SHADER, VS), fs = compile(GL20.GL_FRAGMENT_SHADER, FS);
        prog = GL20.glCreateProgram();
        GL20.glAttachShader(prog, vs);
        GL20.glAttachShader(prog, fs);
        GL20.glLinkProgram(prog);
        if (GL20.glGetProgrami(prog, GL20.GL_LINK_STATUS) == 0) {
            String log = GL20.glGetProgramInfoLog(prog, 2048);
            GL20.glDeleteProgram(prog);
            prog = 0;
            throw new IllegalStateException("overlay program link error: " + log);
        }
        GL20.glDeleteShader(vs);
        GL20.glDeleteShader(fs);
        vao = GL30.glGenVertexArrays();
    }

    private static int compile(int type, String src) {
        int s = GL20.glCreateShader(type);
        GL20.glShaderSource(s, src);
        GL20.glCompileShader(s);
        if (GL20.glGetShaderi(s, GL20.GL_COMPILE_STATUS) == 0) {
            throw new IllegalStateException("overlay shader error: " + GL20.glGetShaderInfoLog(s, 2048));
        }
        return s;
    }

    /** Lays the LOD picture over the current (main) framebuffer. Call once per frame after the pack has finished. */
    public void composite() {
        if (!pending) return;
        pending = false;
        if (failed || colorTex == 0) return;
        try {
            ensureProgram();
        } catch (Throwable t) {
            FarHorizon.LOGGER.error("Far Horizon: overlay composite disabled", t);
            failed = true;
            return;
        }
        int prevProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int prevVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        GlStateManager._activeTexture(GL13.GL_TEXTURE0);
        int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        boolean depthWas = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        boolean blendWas = GL11.glIsEnabled(GL11.GL_BLEND);
        boolean maskWas = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);

        RenderSystem.disableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.enableBlend();
        RenderSystem.blendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ZERO, GL11.GL_ONE);
        GL20.glUseProgram(prog);
        GlStateManager._bindTexture(colorTex);
        GL20.glUniform1i(GL20.glGetUniformLocation(prog, "uTex"), 0);
        GL30.glBindVertexArray(vao);
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);

        GL30.glBindVertexArray(prevVao);
        GL20.glUseProgram(prevProgram);
        GlStateManager._bindTexture(prevTex);
        RenderSystem.defaultBlendFunc();
        if (!blendWas) RenderSystem.disableBlend();
        RenderSystem.depthMask(maskWas);
        if (depthWas) RenderSystem.enableDepthTest();
    }

    private void free() {
        if (fbo != 0) GL30.glDeleteFramebuffers(fbo);
        if (colorTex != 0) GL11.glDeleteTextures(colorTex);
        if (depthTex != 0) GL11.glDeleteTextures(depthTex);
        fbo = colorTex = depthTex = 0;
    }

    public void delete() {
        free();
        if (prog != 0) GL20.glDeleteProgram(prog);
        if (vao != 0) GL30.glDeleteVertexArrays(vao);
        prog = vao = 0;
    }
}
