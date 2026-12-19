package com.farhorizon.client;

import com.farhorizon.FarConfig;
import com.farhorizon.FarHorizon;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexBuffer;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;

/**
 * Draws all clipmap levels. Geometry is ONE static grid mesh shared by every level (positions are integer grid
 * coordinates); the vertex shader fetches height/color from the level texture, so there is no per-chunk mesh and
 * CPU cost does not depend on distance. The grid is split into 32x32 tiles that are culled on the CPU
 * (frustum / vanilla hole / far distance) and drawn in merged runs.
 */
public final class FarRenderer {
    private static final int TILE = 32;

    private static final String VERT = """
            #version 150
            in vec2 aGrid;
            uniform mat4 uProj;
            uniform mat4 uView;
            uniform sampler2D uData;
            uniform ivec2 uBase;
            uniform vec2 uOffset;
            uniform float uCell;
            uniform int uRes;
            uniform float uCamY;
            uniform float uBias;
            uniform float uSea;
            out vec3 vColor;
            out vec3 vSide;
            out float vWater;
            out float vKnown;
            out vec3 vRel;
            out vec3 vNormal;
            flat out vec2 vCell;

            ivec2 texelOf(ivec2 c) {
                return c - uRes * ivec2(floor(vec2(c) / float(uRes)));
            }
            vec4 cellAt(ivec2 c) {
                return texelFetch(uData, texelOf(c), 0);
            }
            vec3 unpackRGB(float f) {
                int v = int(f + 0.5);
                return vec3(float((v >> 16) & 255), float((v >> 8) & 255), float(v & 255)) / 255.0;
            }
            void main() {
                ivec2 c = uBase + ivec2(aGrid);
                vec4 d = cellAt(c);
                float known = d.a > -50000.0 ? 1.0 : 0.0;
                float h = known > 0.5 ? d.a : uSea;
                float hl = cellAt(c + ivec2(-1, 0)).a;
                float hr = cellAt(c + ivec2(1, 0)).a;
                float hd = cellAt(c + ivec2(0, -1)).a;
                float hu = cellAt(c + ivec2(0, 1)).a;
                if (hl < -50000.0) hl = h;
                if (hr < -50000.0) hr = h;
                if (hd < -50000.0) hd = h;
                if (hu < -50000.0) hu = h;
                vNormal = normalize(vec3(hl - hr, 2.0 * uCell, hd - hu));
                vec3 rel = vec3((aGrid.x + 0.5) * uCell + uOffset.x,
                                h - uBias - uCamY,
                                (aGrid.y + 0.5) * uCell + uOffset.y);
                vRel = rel;
                vColor = known > 0.5 ? unpackRGB(d.r) : vec3(0.0);
                vSide = known > 0.5 ? unpackRGB(d.g) : vec3(0.0);
                vWater = known > 0.5 ? d.b : 0.0;
                vKnown = known;
                vCell = vec2(c);
                gl_Position = uProj * (uView * vec4(rel, 1.0));
            }
            """;

    private static final String FRAG = """
            #version 150
            in vec3 vColor;
            in vec3 vSide;
            in float vWater;
            in float vKnown;
            in vec3 vRel;
            in vec3 vNormal;
            flat in vec2 vCell;
            uniform float uHole;
            uniform float uFogStart;
            uniform float uFogEnd;
            uniform vec3 uFogColor;
            uniform float uLight;
            uniform float uNoise;
            out vec4 fragColor;

            float hash(vec2 p) {
                return fract(sin(dot(p, vec2(12.9898, 78.233))) * 43758.5453);
            }
            void main() {
                if (vKnown < 0.999) discard;
                if (max(abs(vRel.x), abs(vRel.z)) < uHole) discard;
                float dist = length(vRel);
                if (dist > uFogEnd) discard;

                // face normal from screen derivatives: steep faces (cliffs, building walls) use the wall color
                vec3 fn = normalize(cross(dFdx(vRel), dFdy(vRel)));
                if (fn.y < 0.0) fn = -fn;
                float steep = 1.0 - smoothstep(0.35, 0.75, fn.y);
                vec3 base = mix(vColor, vSide, steep);
                vec3 n = normalize(mix(normalize(vNormal), fn, steep));

                float diff = 0.55 + 0.45 * max(dot(n, normalize(vec3(0.4, 0.8, 0.3))), 0.0);
                float grain = 1.0 + (hash(vCell) - 0.5) * uNoise; // per-block variation, like texture noise
                vec3 col = base * grain * diff * uLight;
                if (vWater > 0.5) {
                    col *= mix(1.0, 0.45, 1.0 - exp(-vWater * 0.07)); // deeper water is darker
                }
                float f = smoothstep(uFogStart, uFogEnd, dist);
                fragColor = vec4(mix(col, uFogColor, f), 1.0);
            }
            """;

    private final int res;
    private int program, vao, vbo, ebo;
    private int[] tileStart;
    private boolean ok;

    private int uProj, uView, uData, uBase, uOffset, uCell, uRes, uCamY, uBias, uSea,
            uHole, uFogStart, uFogEnd, uFogColor, uLight, uNoise;
    private final FloatBuffer mat = BufferUtils.createFloatBuffer(16);

    public FarRenderer(int res) {
        this.res = res;
        try {
            compile();
            buildMesh();
            ok = true;
        } catch (Throwable t) {
            FarHorizon.LOGGER.error("Far Horizon: renderer init failed, far terrain disabled", t);
            ok = false;
        }
    }

    public boolean isOk() {
        return ok;
    }

    public void disable() {
        ok = false;
    }

    private static int compileShader(int type, String src) {
        int s = GL20.glCreateShader(type);
        GL20.glShaderSource(s, src);
        GL20.glCompileShader(s);
        if (GL20.glGetShaderi(s, GL20.GL_COMPILE_STATUS) == 0) {
            throw new IllegalStateException("Shader compile error: " + GL20.glGetShaderInfoLog(s, 4096));
        }
        return s;
    }

    private void compile() {
        int vs = compileShader(GL20.GL_VERTEX_SHADER, VERT);
        int fs = compileShader(GL20.GL_FRAGMENT_SHADER, FRAG);
        program = GL20.glCreateProgram();
        GL20.glAttachShader(program, vs);
        GL20.glAttachShader(program, fs);
        GL20.glBindAttribLocation(program, 0, "aGrid");
        GL20.glLinkProgram(program);
        if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == 0) {
            throw new IllegalStateException("Program link error: " + GL20.glGetProgramInfoLog(program, 4096));
        }
        GL20.glDeleteShader(vs);
        GL20.glDeleteShader(fs);
        uProj = GL20.glGetUniformLocation(program, "uProj");
        uView = GL20.glGetUniformLocation(program, "uView");
        uData = GL20.glGetUniformLocation(program, "uData");
        uBase = GL20.glGetUniformLocation(program, "uBase");
        uOffset = GL20.glGetUniformLocation(program, "uOffset");
        uCell = GL20.glGetUniformLocation(program, "uCell");
        uRes = GL20.glGetUniformLocation(program, "uRes");
        uCamY = GL20.glGetUniformLocation(program, "uCamY");
        uBias = GL20.glGetUniformLocation(program, "uBias");
        uSea = GL20.glGetUniformLocation(program, "uSea");
        uHole = GL20.glGetUniformLocation(program, "uHole");
        uFogStart = GL20.glGetUniformLocation(program, "uFogStart");
        uFogEnd = GL20.glGetUniformLocation(program, "uFogEnd");
        uFogColor = GL20.glGetUniformLocation(program, "uFogColor");
        uLight = GL20.glGetUniformLocation(program, "uLight");
        uNoise = GL20.glGetUniformLocation(program, "uNoise");
    }

    private void buildMesh() {
        FloatBuffer vb = BufferUtils.createFloatBuffer(res * res * 2);
        for (int z = 0; z < res; z++) {
            for (int x = 0; x < res; x++) {
                vb.put(x).put(z);
            }
        }
        vb.flip();

        int tiles = res / TILE;
        tileStart = new int[tiles * tiles + 1];
        IntBuffer ib = BufferUtils.createIntBuffer((res - 1) * (res - 1) * 6);
        int pos = 0;
        for (int tz = 0; tz < tiles; tz++) {
            for (int tx = 0; tx < tiles; tx++) {
                tileStart[tz * tiles + tx] = pos;
                int qx0 = tx * TILE, qx1 = Math.min(qx0 + TILE, res - 1);
                int qz0 = tz * TILE, qz1 = Math.min(qz0 + TILE, res - 1);
                for (int qz = qz0; qz < qz1; qz++) {
                    for (int qx = qx0; qx < qx1; qx++) {
                        int a = qz * res + qx, b = a + 1, c = a + res, d = c + 1;
                        ib.put(a).put(c).put(b).put(b).put(c).put(d);
                        pos += 6;
                    }
                }
            }
        }
        tileStart[tiles * tiles] = pos;
        ib.flip();

        vao = GL30.glGenVertexArrays();
        GL30.glBindVertexArray(vao);
        vbo = GL15.glGenBuffers();
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, vb, GL15.GL_STATIC_DRAW);
        GL20.glEnableVertexAttribArray(0);
        GL20.glVertexAttribPointer(0, 2, GL11.GL_FLOAT, false, 8, 0L);
        ebo = GL15.glGenBuffers();
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, ebo);
        GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, ib, GL15.GL_STATIC_DRAW);
        GL30.glBindVertexArray(0);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        VertexBuffer.unbind();
    }

    private void setMat(int loc, Matrix4f m) {
        m.get(mat);
        GL20.glUniformMatrix4fv(loc, false, mat);
    }

    public void draw(FarSession s, Matrix4f viewIn, Matrix4f projIn, Camera cam, float partialTick) {
        if (!ok) return;
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = s.level;
        Vec3 cp = cam.getPosition();
        double camX = cp.x, camY = cp.y, camZ = cp.z;
        int rd = mc.options.getEffectiveRenderDistance();
        float far = FarConfig.farDistance * 16f;

        // Vanilla's far plane is only ~4x render distance, so build our own projection with the same FOV/aspect
        // and the same near plane (0.05) - keeping near equal keeps depth comparable with vanilla geometry.
        float m11 = projIn.m11(), m00 = projIn.m00();
        if (!(m11 > 0f) || !(m00 > 0f)) return;
        float fovY = 2f * (float) Math.atan(1.0 / m11);
        float aspect = m11 / m00;
        Matrix4f proj = new Matrix4f().setPerspective(fovY, aspect, 0.05f, far * 1.5f + 512f);
        Matrix4f view = new Matrix4f(viewIn).setTranslation(0f, 0f, 0f); // rotation only, we work camera-relative
        FrustumIntersection fi = new FrustumIntersection(new Matrix4f(proj).mul(view));

        float[] fc = RenderSystem.getShaderFogColor();
        float tod = level.getTimeOfDay(partialTick);
        float v = 1.0f - (Mth.cos(tod * (float) (Math.PI * 2.0)) * 2.0f + 0.2f);
        float light = (1.0f - Mth.clamp(v, 0f, 1f)) * 0.8f + 0.2f;
        float fogStart = Math.max(rd * 16f, far * FarConfig.fogStart / 100f);
        float minY = level.getMinBuildHeight() - (float) camY;
        float maxY = level.getMaxBuildHeight() + 64f - (float) camY;
        boolean cull = FarConfig.frustumCulling;

        // Shader pack active (Oculus/Iris): we are drawing into the pack's G-buffer. Write only the first colour
        // attachment (colortex0) and leave the others untouched; skip entirely if nothing is drawn to colour
        // (depth-only passes such as the shadow map).
        int[] prevDraw = null;
        if (ShaderCompat.packInUse()) {
            int n = Math.max(1, Math.min(8, GL11.glGetInteger(GL20.GL_MAX_DRAW_BUFFERS)));
            prevDraw = new int[n];
            for (int i = 0; i < n; i++) prevDraw[i] = GL11.glGetInteger(GL20.GL_DRAW_BUFFER0 + i);
            if (prevDraw[0] == GL11.GL_NONE) return;
            GL20.glDrawBuffers(new int[]{prevDraw[0]});
            RenderSystem.colorMask(true, true, true, true);
        }

        int prevProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        RenderSystem.enableDepthTest();
        RenderSystem.depthFunc(GL11.GL_LEQUAL);
        RenderSystem.depthMask(true);
        RenderSystem.disableBlend();
        RenderSystem.disableCull();

        GL20.glUseProgram(program);
        GL30.glBindVertexArray(vao);
        GlStateManager._activeTexture(GL13.GL_TEXTURE0);
        GL20.glUniform1i(uData, 0);
        setMat(uProj, proj);
        setMat(uView, view);
        GL20.glUniform1i(uRes, res);
        GL20.glUniform1f(uCamY, (float) camY);
        GL20.glUniform1f(uSea, level.getSeaLevel());
        GL20.glUniform1f(uFogStart, fogStart);
        GL20.glUniform1f(uFogEnd, far);
        GL20.glUniform3f(uFogColor, fc[0], fc[1], fc[2]);
        GL20.glUniform1f(uLight, light);

        int tiles = res / TILE;
        int total = tiles * tiles;

        for (int li = 0; li < s.levels.length; li++) {
            ClipLevel L = s.levels[li];
            int cell = L.cell;
            long baseX = Math.floorDiv((long) Math.floor(camX), (long) cell) - res / 2;
            long baseZ = Math.floorDiv((long) Math.floor(camZ), (long) cell) - res / 2;
            float offX = (float) (baseX * (double) cell - camX);
            float offZ = (float) (baseZ * (double) cell - camZ);
            float hole = li == 0
                    ? Math.max(0f, (rd - FarConfig.vanillaOverlap) * 16f)
                    : (res / 2f - 3f) * (cell / 2f); // finer level covers (res/2 - 1) of its cells around the camera
            if (hole >= far) continue; // this level lies entirely inside the finer one / beyond nothing to show

            GlStateManager._bindTexture(L.texId);
            GL20.glUniform2i(uBase, (int) baseX, (int) baseZ);
            GL20.glUniform2f(uOffset, offX, offZ);
            GL20.glUniform1f(uCell, cell);
            GL20.glUniform1f(uBias, FarConfig.heightBias * (float) (1 << li));
            GL20.glUniform1f(uHole, hole);
            GL20.glUniform1f(uNoise, li < 2 ? 0.10f : 0.05f);

            int run = -1;
            for (int t = 0; t <= total; t++) {
                boolean vis = false;
                if (t < total) {
                    int tx = t % tiles, tz = t / tiles;
                    int gx0 = tx * TILE, gx1 = Math.min(gx0 + TILE, res - 1);
                    int gz0 = tz * TILE, gz1 = Math.min(gz0 + TILE, res - 1);
                    float x0 = (gx0 + 0.5f) * cell + offX, x1 = (gx1 + 0.5f) * cell + offX;
                    float z0 = (gz0 + 0.5f) * cell + offZ, z1 = (gz1 + 0.5f) * cell + offZ;
                    vis = true;
                    if (cull) {
                        if (hole > 0f && x0 > -hole && x1 < hole && z0 > -hole && z1 < hole) vis = false; // inside finer area
                        if (vis) {
                            float nx = x0 > 0f ? x0 : (x1 < 0f ? -x1 : 0f);
                            float nz = z0 > 0f ? z0 : (z1 < 0f ? -z1 : 0f);
                            if (nx * nx + nz * nz > far * far) vis = false; // beyond far distance
                        }
                        if (vis && !fi.testAab(x0, minY, z0, x1, maxY, z1)) vis = false; // outside the view
                    }
                }
                if (vis) {
                    if (run < 0) run = t;
                } else if (run >= 0) {
                    GL11.glDrawElements(GL11.GL_TRIANGLES, tileStart[t] - tileStart[run], GL11.GL_UNSIGNED_INT,
                            (long) tileStart[run] * 4L);
                    run = -1;
                }
            }
        }

        GL30.glBindVertexArray(0);
        GL20.glUseProgram(prevProgram);
        if (prevDraw != null) GL20.glDrawBuffers(prevDraw);
        VertexBuffer.unbind();
        RenderSystem.enableCull();
        RenderSystem.depthFunc(GL11.GL_LEQUAL);
    }

    public void delete() {
        if (program != 0) GL20.glDeleteProgram(program);
        if (vao != 0) GL30.glDeleteVertexArrays(vao);
        if (vbo != 0) GL15.glDeleteBuffers(vbo);
        if (ebo != 0) GL15.glDeleteBuffers(ebo);
        program = vao = vbo = ebo = 0;
    }
}
