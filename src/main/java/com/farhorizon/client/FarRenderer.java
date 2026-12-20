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

    /** Shared by both stages: reads one clipmap cell and rejects texels that belong to another torus lap. */
    private static final String COMMON = """
            #version 150
            uniform int uRes;
            const int WRAP_BIAS = 262144;

            // d = (top rgb, wall rgb, water depth + 256*wrapTagX + 65536*wrapTagZ, height). Returns height -100000 if unknown/stale.
            vec4 fetchCell(sampler2D s, ivec2 c) {
                ivec2 cp = c + ivec2(uRes * WRAP_BIAS);
                ivec2 m = cp % ivec2(uRes);
                ivec2 w = (cp - m) / ivec2(uRes) - ivec2(WRAP_BIAS);
                vec4 d = texelFetch(s, m, 0);
                int tag = int(d.b + 0.5);
                if (d.a < -50000.0 || ((tag >> 8) & 255) != (w.x & 255) || ((tag >> 16) & 255) != (w.y & 255)) {
                    return vec4(0.0, 0.0, 0.0, -100000.0);
                }
                return vec4(d.r, d.g, float(tag & 255), d.a);
            }
            """;

    private static final String VERT = COMMON + """
            in vec3 aGrid;               // smooth mesh: (x, z, 0)   blocky mesh: (cellX, cellZ, vertexType 0..7)
            uniform mat4 uProj;
            uniform mat4 uView;
            uniform sampler2D uData;
            uniform ivec2 uBase;
            uniform vec2 uOffset;
            uniform float uCell;
            uniform float uCamY;
            uniform float uBias;
            uniform float uSea;
            uniform int uBlocky;
            out vec3 vColor;
            out vec3 vSide;
            out float vWater;
            out float vKnown;
            out vec3 vRel;
            out vec3 vNormal;
            out float vViewZ;
            flat out vec2 vCell;
            flat out float fWall;        // blocky only (taken from the triangle's last vertex)
            flat out vec3 fWallColor;
            flat out float fShade;

            vec3 unpackRGB(float f) {
                int v = int(f + 0.5);
                return vec3(float((v >> 16) & 255), float((v >> 8) & 255), float(v & 255)) / 255.0;
            }
            void main() {
                ivec2 c = uBase + ivec2(aGrid.xy);
                vec4 d = fetchCell(uData, c);
                float known = d.a > -50000.0 ? 1.0 : 0.0;
                float h = known > 0.5 ? d.a : uSea;
                vec3 rel;
                fWall = 0.0;
                fWallColor = vec3(0.0);
                fShade = 1.0;
                if (uBlocky == 1) {
                    // every cell is a column: 4 top corners (type 0-3), 2 bottom corners of the east wall (4,5)
                    // and 2 of the south wall (6,7). Wall top edges reuse top corners.
                    int t = int(aGrid.z + 0.5);
                    vec2 corner;
                    ivec2 nb = ivec2(0);
                    bool wall = false;
                    if (t < 4) {
                        corner = vec2(float(t & 1), float((t >> 1) & 1));
                    } else if (t < 6) {
                        corner = vec2(1.0, float(t - 4));
                        nb = ivec2(1, 0);
                        wall = true;
                        fShade = 0.6;
                    } else {
                        corner = vec2(float(t - 6), 1.0);
                        nb = ivec2(0, 1);
                        wall = true;
                        fShade = 0.8;
                    }
                    float y = h;
                    vec3 wallCol = known > 0.5 ? unpackRGB(d.g) : vec3(0.0);
                    if (wall && known > 0.5) {
                        vec4 dn = fetchCell(uData, c + nb);
                        if (dn.a > -50000.0) {
                            y = dn.a;                                   // wall reaches down/up to the neighbour's top
                            if (dn.a > h) wallCol = unpackRGB(dn.g);    // the taller column owns the wall material
                        }
                    }
                    fWall = wall ? 1.0 : 0.0;
                    fWallColor = wallCol;
                    vNormal = vec3(0.0, 1.0, 0.0);
                    rel = vec3((aGrid.x + corner.x) * uCell + uOffset.x,
                               y - uBias - uCamY,
                               (aGrid.y + corner.y) * uCell + uOffset.y);
                } else {
                    float hl = fetchCell(uData, c + ivec2(-1, 0)).a;
                    float hr = fetchCell(uData, c + ivec2(1, 0)).a;
                    float hd = fetchCell(uData, c + ivec2(0, -1)).a;
                    float hu = fetchCell(uData, c + ivec2(0, 1)).a;
                    if (hl < -50000.0) hl = h;
                    if (hr < -50000.0) hr = h;
                    if (hd < -50000.0) hd = h;
                    if (hu < -50000.0) hu = h;
                    vNormal = normalize(vec3(hl - hr, 2.0 * uCell, hd - hu));
                    rel = vec3((aGrid.x + 0.5) * uCell + uOffset.x,
                               h - uBias - uCamY,
                               (aGrid.y + 0.5) * uCell + uOffset.y);
                }
                vRel = rel;
                vColor = known > 0.5 ? unpackRGB(d.r) : vec3(0.0);
                vSide = known > 0.5 ? unpackRGB(d.g) : vec3(0.0);
                vWater = known > 0.5 ? d.b : 0.0;
                vKnown = known;
                vCell = vec2(c);
                vec4 vp = uView * vec4(rel, 1.0);
                vViewZ = vp.z;
                gl_Position = uProj * vp;
            }
            """;

    private static final String FRAG = COMMON + """
            in vec3 vColor;
            in vec3 vSide;
            in float vWater;
            in float vKnown;
            in vec3 vRel;
            in vec3 vNormal;
            in float vViewZ;
            flat in vec2 vCell;
            flat in float fWall;
            flat in vec3 fWallColor;
            flat in float fShade;
            uniform float uFogStart;
            uniform float uFogEnd;
            uniform vec3 uFogColor;
            uniform float uLight;
            uniform sampler2D uLightmap;
            uniform int uUseLightmap;
            uniform float uNoise;
            uniform float uCell;
            uniform int uBlocky;
            uniform float uOuter;      // this band is drawn up to this chebyshev distance
            uniform float uFineOuter;  // the finer band covers everything up to this distance
            // finer level (fallback): this level is only drawn where the finer one has no data
            uniform sampler2D uFine;
            uniform int uHasFine;
            uniform int uFineBlocky;
            uniform ivec2 uFineBase;
            uniform vec2 uFineOffset;
            uniform float uFineCell;
            // chunks already covered by vanilla terrain
            uniform sampler2D uMask;
            uniform int uUseMask;
            uniform ivec2 uCamChunk;
            uniform vec2 uCamFrac;
            uniform int uMaskR;
            // depth compatible with the vanilla / shader pack projection
            uniform int uDepthMode;
            uniform float uDepthK;
            uniform float uDepthN;
            uniform float uDepthZs;
            uniform float uDepthZMax;
            uniform float uDepthC;
            // overlay mode (shader packs): test against the pack's depth texture, fade out through alpha
            uniform sampler2D uScene;
            uniform int uSceneOn;
            uniform vec2 uViewport;
            uniform float uSceneFar;
            uniform int uAlphaFog;
            uniform float uVanillaFog;   // distance (cylinder) up to which vanilla terrain is still visible
            out vec4 fragColor;

            float hash(vec2 p) {
                return fract(sin(dot(p, vec2(12.9898, 78.233))) * 43758.5453);
            }
            // exact vanilla depth up to uDepthZs, beyond that the distance is squeezed into (uDepthZs, uDepthZMax)
            // so a shader pack (fog, DoF, TAA) still treats the LOD as real terrain and not as sky / full fog
            float lodDepth(float z) {
                float e = z;
                if (z > uDepthZs) {
                    float u = z - uDepthZs;
                    e = uDepthZs + (uDepthZMax - uDepthZs) * u / (u + uDepthC);
                }
                return uDepthK * (1.0 - uDepthN / e);
            }
            float exactDepth(float z) {
                z = min(z, uSceneFar);
                return uDepthK * (1.0 - uDepthN / z);
            }
            void main() {
                // derivatives first, before any discard
                vec3 fn = normalize(cross(dFdx(vRel), dFdy(vRel)));
                if (fn.y < 0.0) fn = -fn;

                if (vKnown < 0.999) discard;
                float dist = length(vRel);
                if (dist > uFogEnd) discard;
                float cheb = max(abs(vRel.x), abs(vRel.z));
                if (cheb > uOuter) discard;

                if (uUseMask == 1) {
                    ivec2 ci = ivec2(floor((vRel.xz + uCamFrac) / 16.0));
                    if (abs(ci.x) <= uMaskR && abs(ci.y) <= uMaskR) {
                        ivec2 a = (uCamChunk + ci) & ivec2(127);
                        // vanilla terrain is fogged away beyond the render distance (also straight DOWN when you fly high):
                        // only hide the LOD where vanilla really shows the terrain
                        if (texelFetch(uMask, a, 0).r > 0.5 && max(length(vRel.xz), abs(vRel.y)) < uVanillaFog) discard;
                    }
                }
                if (uHasFine == 1 && cheb < uFineOuter - uCell) { // one coarse cell of overlap hides the seam
                    if (uFineBlocky == 1) {
                        ivec2 q = ivec2(floor((vRel.xz - uFineOffset) / uFineCell));
                        if (q.x >= 0 && q.y >= 0 && q.x < uRes && q.y < uRes) {
                            if (fetchCell(uFine, uFineBase + q).a > -50000.0) discard;
                        }
                    } else {
                        ivec2 q = ivec2(floor((vRel.xz - uFineOffset) / uFineCell - 0.5));
                        if (q.x >= 0 && q.y >= 0 && q.x < uRes - 1 && q.y < uRes - 1) {
                            ivec2 c0 = uFineBase + q;
                            if (fetchCell(uFine, c0).a > -50000.0
                                    && fetchCell(uFine, c0 + ivec2(1, 0)).a > -50000.0
                                    && fetchCell(uFine, c0 + ivec2(0, 1)).a > -50000.0
                                    && fetchCell(uFine, c0 + ivec2(1, 1)).a > -50000.0) discard;
                        }
                    }
                }

                if (uSceneOn == 1) {
                    vec2 sz = vec2(textureSize(uScene, 0));
                    float sd = texelFetch(uScene, ivec2(gl_FragCoord.xy / uViewport * sz), 0).r;
                    if (exactDepth(-vViewZ) >= sd) discard; // something real is in front
                }

                vec3 base;
                float diff;
                if (uBlocky == 1) {
                    // classic block face shading: top 1.0, north/south 0.8, east/west 0.6
                    base = fWall > 0.5 ? fWallColor : vColor;
                    diff = fShade;
                } else {
                    // steep faces (cliffs) use the wall color
                    float steep = 1.0 - smoothstep(0.35, 0.75, fn.y);
                    base = mix(vColor, vSide, steep);
                    vec3 n = normalize(mix(normalize(vNormal), fn, steep));
                    // divided by the value of flat ground, so smooth levels are exactly as bright as blocky ones (no brightness steps)
                    diff = (0.55 + 0.45 * max(dot(n, normalize(vec3(0.4, 0.8, 0.3))), 0.0)) / 0.9316;
                }
                float grain = 1.0 + (hash(vCell) - 0.5) * uNoise;
                // the real vanilla lightmap (sky light 15): exact day/night, moon, rain, gamma setting
                vec3 lightCol = uUseLightmap == 1 ? texture(uLightmap, vec2(0.5 / 16.0, 15.0 / 16.0)).rgb : vec3(uLight);
                vec3 col = base * grain * diff * lightCol;
                if (vWater > 0.5 && fWall < 0.5) {
                    col *= mix(1.0, 0.45, 1.0 - exp(-vWater * 0.07)); // deeper water is darker
                }
                float f = smoothstep(uFogStart, uFogEnd, dist);
                fragColor = uAlphaFog == 1 ? vec4(col, 1.0 - f) : vec4(mix(col, uFogColor, f), 1.0);
                gl_FragDepth = uDepthMode == 1 ? clamp(lodDepth(-vViewZ), 0.0, 1.0) : gl_FragCoord.z;
            }
            """;

    private final int res;
    private int program, progDepth, progPlain, vao, vbo, ebo;
    private int vaoB, vboB, eboB;
    private int[] tileStart, tileStartB;
    private boolean blockyBuilt;
    private boolean ok;

    private final java.util.HashMap<String, Integer> uniDepth = new java.util.HashMap<>(), uniPlain = new java.util.HashMap<>();
    private java.util.HashMap<String, Integer> uni = uniPlain;
    private final FloatBuffer mat = BufferUtils.createFloatBuffer(16);

    private int u(String name) {
        Integer v = uni.get(name);
        if (v == null) {
            v = GL20.glGetUniformLocation(program, name);
            uni.put(name, v);
        }
        return v;
    }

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

    private static final String DEPTH_LINE = "gl_FragDepth = uDepthMode == 1 ? clamp(lodDepth(-vViewZ), 0.0, 1.0) : gl_FragCoord.z;";

    private int link(int vs, String fsSrc) {
        int fs = compileShader(GL20.GL_FRAGMENT_SHADER, fsSrc);
        int pr = GL20.glCreateProgram();
        GL20.glAttachShader(pr, vs);
        GL20.glAttachShader(pr, fs);
        GL20.glBindAttribLocation(pr, 0, "aGrid");
        GL20.glLinkProgram(pr);
        if (GL20.glGetProgrami(pr, GL20.GL_LINK_STATUS) == 0) {
            throw new IllegalStateException("Program link error: " + GL20.glGetProgramInfoLog(pr, 4096));
        }
        GL20.glDeleteShader(fs);
        return pr;
    }

    /**
     * Two variants: with gl_FragDepth (shader-pack depth modes) and without it. A shader that writes gl_FragDepth
     * loses early depth testing completely, so the plain variant (no pack) keeps it and skips shading hidden fragments.
     */
    private void compile() {
        int vs = compileShader(GL20.GL_VERTEX_SHADER, VERT);
        progDepth = link(vs, FRAG);
        progPlain = link(vs, FRAG.replace(DEPTH_LINE, ""));
        GL20.glDeleteShader(vs);
        program = progPlain;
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

    /** Block-column mesh: per cell 8 vertices (4 top corners + 2 bottom corners of its east wall + 2 of its south wall). */
    private void buildBlockyMesh() {
        int cells = res * res;
        java.nio.ShortBuffer vb = BufferUtils.createShortBuffer(cells * 8 * 4);
        for (int z = 0; z < res; z++) {
            for (int x = 0; x < res; x++) {
                for (int t = 0; t < 8; t++) {
                    vb.put((short) x).put((short) z).put((short) t).put((short) 0);
                }
            }
        }
        vb.flip();

        int tiles = res / TILE;
        tileStartB = new int[tiles * tiles + 1];
        IntBuffer ib = BufferUtils.createIntBuffer(cells * 18);
        int pos = 0;
        for (int tz = 0; tz < tiles; tz++) {
            for (int tx = 0; tx < tiles; tx++) {
                tileStartB[tz * tiles + tx] = pos;
                for (int qz = tz * TILE; qz < (tz + 1) * TILE; qz++) {
                    for (int qx = tx * TILE; qx < (tx + 1) * TILE; qx++) {
                        int b = (qz * res + qx) * 8;
                        // triangles end with the vertex that carries the flat (per-face) data: top corners for the
                        // top face, a bottom corner for walls
                        ib.put(b).put(b + 2).put(b + 1).put(b + 1).put(b + 2).put(b + 3);       // top
                        ib.put(b + 1).put(b + 3).put(b + 4).put(b + 3).put(b + 5).put(b + 4);   // east wall
                        ib.put(b + 2).put(b + 3).put(b + 6).put(b + 3).put(b + 7).put(b + 6);   // south wall
                        pos += 18;
                    }
                }
            }
        }
        tileStartB[tiles * tiles] = pos;
        ib.flip();

        vaoB = GL30.glGenVertexArrays();
        GL30.glBindVertexArray(vaoB);
        vboB = GL15.glGenBuffers();
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vboB);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, vb, GL15.GL_STATIC_DRAW);
        GL20.glEnableVertexAttribArray(0);
        GL20.glVertexAttribPointer(0, 3, GL11.GL_SHORT, false, 8, 0L);
        eboB = GL15.glGenBuffers();
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, eboB);
        GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, ib, GL15.GL_STATIC_DRAW);
        GL30.glBindVertexArray(0);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        VertexBuffer.unbind();
        blockyBuilt = true;
    }

    private void setMat(int loc, Matrix4f m) {
        m.get(mat);
        GL20.glUniformMatrix4fv(loc, false, mat);
    }

    private static boolean maskCovers(CoverMask m, double camX, double camZ, float x0, float x1, float z0, float z1) {
        int cx0 = (int) Math.floor((camX + x0) / 16.0), cx1 = (int) Math.floor((camX + x1) / 16.0);
        int cz0 = (int) Math.floor((camZ + z0) / 16.0), cz1 = (int) Math.floor((camZ + z1) / 16.0);
        if ((long) (cx1 - cx0 + 1) * (cz1 - cz0 + 1) > 100L) return false;
        for (int cz = cz0; cz <= cz1; cz++) {
            for (int cx = cx0; cx <= cx1; cx++) {
                if (!m.covered(cx, cz)) return false;
            }
        }
        return true;
    }

    public void draw(FarSession s, Matrix4f viewIn, Matrix4f projIn, Camera cam, float partialTick) {
        if (!ok) return;
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = s.level;
        CoverMask mask = s.mask;
        Vec3 cp = cam.getPosition();
        double camX = cp.x, camY = cp.y, camZ = cp.z;
        int rd = mc.options.getEffectiveRenderDistance();
        float far = FarConfig.farDistance * 16f;

        float m11 = projIn.m11(), m00 = projIn.m00();
        if (!(m11 > 0f) || !(m00 > 0f)) return;
        float fovY = 2f * (float) Math.atan(1.0 / m11);
        float aspect = m11 / m00;

        // Depth: vanilla / shader-pack code reconstructs positions from the depth buffer with the VANILLA projection.
        // We rasterise with our own (much farther) projection but WRITE depth as the vanilla projection would,
        // so fog, shadows, TAA reprojection etc. in a shader pack see correct distances for the LOD.
        float pm22 = projIn.m22(), pm32 = projIn.m32();
        float vn = pm32 / (pm22 - 1f), vf = pm32 / (pm22 + 1f);
        boolean depthOk = vn > 0f && vn < 2f && vf > vn * 10f && vf < 100000f;
        float near = depthOk ? vn : 0.05f;
        Matrix4f proj = new Matrix4f().setPerspective(fovY, aspect, near, far * 1.5f + 512f);
        // keep the sub-pixel TAA jitter of the original projection, otherwise the LOD shimmers/smears against the world
        proj.m20(projIn.m20()).m21(projIn.m21()).m30(projIn.m30()).m31(projIn.m31());
        Matrix4f view = new Matrix4f(viewIn).setTranslation(0f, 0f, 0f); // rotation only, we work camera-relative
        FrustumIntersection fi = new FrustumIntersection(new Matrix4f(proj).mul(view));

        float[] fc = RenderSystem.getShaderFogColor();
        float tod = level.getTimeOfDay(partialTick);
        float v = 1.0f - (Mth.cos(tod * (float) (Math.PI * 2.0)) * 2.0f + 0.2f);
        float light = (1.0f - Mth.clamp(v, 0f, 1f)) * 0.8f + 0.2f;
        if (!level.dimensionType().hasSkyLight()) light = 0.8f; // The End: no day/night cycle
        boolean noFog = FogControl.active() && !level.dimensionType().hasCeiling();
        float fogStart = noFog ? far - 0.01f : Math.max(rd * 16f, far * FarConfig.fogStart / 100f);
        float minY = level.getMinBuildHeight() - (float) camY;
        float maxY = level.getMaxBuildHeight() + 64f - (float) camY;
        boolean cull = FarConfig.frustumCulling;

        int blockyN = Math.min(FarConfig.blockyLevels, s.levels.length);
        if (blockyN > 0 && !blockyBuilt) buildBlockyMesh();

        boolean pack = ShaderCompat.packInUse();
        boolean overlay = false;
        int sceneDepthTex = 0;
        int[] vp = new int[4];
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, vp);
        if (pack && FarConfig.shaderMode == 0 && depthOk && s.overlay.isUsable()) {
            // the pack's depth buffer is a texture attached to the framebuffer that is bound right now
            int fb = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
            if (fb != 0 && GL30.glGetFramebufferAttachmentParameteri(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT,
                    GL30.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE) == GL11.GL_TEXTURE) {
                sceneDepthTex = GL30.glGetFramebufferAttachmentParameteri(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT,
                        GL30.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
            }
            if (sceneDepthTex != 0 && s.overlay.begin(vp[2], vp[3])) overlay = true;
        }

        int[] prevDraw = null;
        if (pack && !overlay) {
            int n = Math.max(1, Math.min(8, GL11.glGetInteger(GL20.GL_MAX_DRAW_BUFFERS)));
            prevDraw = new int[n];
            for (int i = 0; i < n; i++) prevDraw[i] = GL11.glGetInteger(GL20.GL_DRAW_BUFFER0 + i);
            if (prevDraw[0] == GL11.GL_NONE) return;
            GL20.glDrawBuffers(new int[]{prevDraw[0]});
            RenderSystem.colorMask(true, true, true, true);
        }

        int prevProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        GlStateManager._activeTexture(GL13.GL_TEXTURE1);
        int prevTex1 = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GlStateManager._bindTexture(mask.texId());
        GlStateManager._activeTexture(GL13.GL_TEXTURE2);
        int prevTex2 = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int prevTex3 = 0;
        if (overlay) {
            GlStateManager._activeTexture(GL13.GL_TEXTURE3);
            prevTex3 = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            GlStateManager._bindTexture(sceneDepthTex);
        }
        int lmId = 0, prevTex4 = 0;
        if (!pack) {
            try {
                lmId = RenderSystem.getShaderTexture(2); // vanilla lightmap, already set up by the level renderer
                if (lmId != 0 && !GL11.glIsTexture(lmId)) lmId = 0;
            } catch (Throwable t) {
                lmId = 0;
            }
        }
        if (lmId != 0) {
            GlStateManager._activeTexture(GL13.GL_TEXTURE4);
            prevTex4 = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            GlStateManager._bindTexture(lmId);
        }
        GlStateManager._activeTexture(GL13.GL_TEXTURE0);

        RenderSystem.enableDepthTest();
        RenderSystem.depthFunc(GL11.GL_LEQUAL);
        RenderSystem.depthMask(true);
        RenderSystem.disableBlend();
        RenderSystem.disableCull();

        try {
            boolean wantDepth = depthOk && !overlay;
            program = wantDepth ? progDepth : progPlain;
            uni = wantDepth ? uniDepth : uniPlain;
            GL20.glUseProgram(program);
            GL30.glBindVertexArray(vao);
            GL20.glUniform1i(u("uData"), 0);
            GL20.glUniform1i(u("uMask"), 1);
            GL20.glUniform1i(u("uFine"), 2);
            setMat(u("uProj"), proj);
            setMat(u("uView"), view);
            GL20.glUniform1i(u("uRes"), res);
            GL20.glUniform1f(u("uCamY"), (float) camY);
            GL20.glUniform1f(u("uSea"), level.getSeaLevel());
            GL20.glUniform1f(u("uFogStart"), fogStart);
            GL20.glUniform1f(u("uFogEnd"), far);
            GL20.glUniform3f(u("uFogColor"), fc[0], fc[1], fc[2]);
            GL20.glUniform1f(u("uLight"), light);
            GL20.glUniform1i(u("uLightmap"), 4);
            GL20.glUniform1i(u("uUseLightmap"), lmId != 0 ? 1 : 0);

            GL20.glUniform1i(u("uDepthMode"), depthOk && !overlay ? 1 : 0);
            GL20.glUniform1i(u("uScene"), 3);
            GL20.glUniform1i(u("uSceneOn"), overlay ? 1 : 0);
            GL20.glUniform1i(u("uAlphaFog"), overlay ? 1 : 0);
            GL20.glUniform2f(u("uViewport"), Math.max(1, vp[2]), Math.max(1, vp[3]));
            GL20.glUniform1f(u("uVanillaFog"), Math.max(8f, rd * 16f - 8f));
            GL20.glUniform1f(u("uSceneFar"), depthOk ? 0.99999f * vf : 1000f);
            if (depthOk) {
                double k = vf / (double) (vf - vn);
                float zMax, zs, cc;
                if (FarConfig.shaderDepthCompress) {
                    zMax = 0.95f * vf;
                    zs = Math.min(rd * 16f, 0.5f * zMax);
                    cc = Math.max(1f, (far - zs) * 0.35f);
                } else {
                    zs = 0.99f * vf;
                    zMax = 0.9999f * vf;
                    cc = Math.max(1f, far);
                }
                GL20.glUniform1f(u("uDepthK"), (float) k);
                GL20.glUniform1f(u("uDepthN"), vn);
                GL20.glUniform1f(u("uDepthZs"), zs);
                GL20.glUniform1f(u("uDepthZMax"), zMax);
                GL20.glUniform1f(u("uDepthC"), cc);
            }

            int camCx = (int) Math.floor(camX / 16.0), camCz = (int) Math.floor(camZ / 16.0);
            boolean useMask = mask.trusted() >= 0;
            // high above the ground vanilla fogs the terrain below away, so the LOD must be drawn there:
            // do not cull tiles by "covered by vanilla" then (the shader still hides what vanilla really shows)
            boolean high = camY - level.getSeaLevel() > rd * 16f * 0.45f;
            GL20.glUniform1i(u("uUseMask"), useMask ? 1 : 0);
            GL20.glUniform2i(u("uCamChunk"), camCx, camCz);
            GL20.glUniform2f(u("uCamFrac"), (float) (camX - camCx * 16.0), (float) (camZ - camCz * 16.0));
            GL20.glUniform1i(u("uMaskR"), Math.max(0, mask.trusted()));

            int tiles = res / TILE;
            int total = tiles * tiles;
            int nl = s.levels.length;
            long[] bx = new long[nl], bz = new long[nl];
            float[] ox = new float[nl], oz = new float[nl];
            for (int li = 0; li < nl; li++) {
                int cell = s.levels[li].cell;
                bx[li] = Math.floorDiv((long) Math.floor(camX), (long) cell) - res / 2;
                bz[li] = Math.floorDiv((long) Math.floor(camZ), (long) cell) - res / 2;
                ox[li] = (float) (bx[li] * (double) cell - camX);
                oz[li] = (float) (bz[li] * (double) cell - camZ);
            }

            for (int li = 0; li < nl; li++) {
                ClipLevel L = s.levels[li];
                int cell = L.cell;
                float offX = ox[li], offZ = oz[li];
                boolean bl = li < blockyN;
                int[] ts = bl ? tileStartB : tileStart;
                GL30.glBindVertexArray(bl ? vaoB : vao);
                // Coarse levels are culled only where the finer level reliably has data (its inner ~75%);
                // the outer ring stays drawn as a fallback and the shader discards it wherever the finer level is known.
                float outer = FarConfig.lodOuter(li, nl, res);
                float fineOuter = li == 0 ? 0f : FarConfig.lodOuter(li - 1, nl, res);
                // skip coarse tiles that lie entirely inside the finer band (its inner 75% is reliably loaded)
                float hole = fineOuter * 0.75f;

                GlStateManager._activeTexture(GL13.GL_TEXTURE2);
                GlStateManager._bindTexture(s.levels[Math.max(0, li - 1)].texId);
                GlStateManager._activeTexture(GL13.GL_TEXTURE0);
                GlStateManager._bindTexture(L.texId);

                GL20.glUniform2i(u("uBase"), (int) bx[li], (int) bz[li]);
                GL20.glUniform2f(u("uOffset"), offX, offZ);
                GL20.glUniform1f(u("uCell"), cell);
                GL20.glUniform1i(u("uBlocky"), bl ? 1 : 0);
                GL20.glUniform1f(u("uOuter"), outer);
                GL20.glUniform1f(u("uFineOuter"), fineOuter);
                // real block tops only need a small offset against the vanilla surface; smooth levels sink more
                GL20.glUniform1f(u("uBias"), bl ? FarConfig.heightBias * 0.25f * cell : FarConfig.heightBias * (float) (1 << li));
                GL20.glUniform1f(u("uNoise"), li < 2 ? 0.10f : 0.05f);
                GL20.glUniform1i(u("uHasFine"), li > 0 ? 1 : 0);
                if (li > 0) {
                    GL20.glUniform2i(u("uFineBase"), (int) bx[li - 1], (int) bz[li - 1]);
                    GL20.glUniform2f(u("uFineOffset"), ox[li - 1], oz[li - 1]);
                    GL20.glUniform1f(u("uFineCell"), cell / 2f);
                    GL20.glUniform1i(u("uFineBlocky"), (li - 1) < blockyN ? 1 : 0);
                }

                int run = -1;
                for (int t = 0; t <= total; t++) {
                    boolean vis = false;
                    if (t < total) {
                        int tx = t % tiles, tz = t / tiles;
                        int gx0 = tx * TILE, gz0 = tz * TILE;
                        int gx1 = bl ? gx0 + TILE : Math.min(gx0 + TILE, res - 1);
                        int gz1 = bl ? gz0 + TILE : Math.min(gz0 + TILE, res - 1);
                        float sh = bl ? 0f : 0.5f; // smooth vertices sit at cell centers, block columns span the whole cell
                        float x0 = (gx0 + sh) * cell + offX, x1 = (gx1 + sh) * cell + offX;
                        float z0 = (gz0 + sh) * cell + offZ, z1 = (gz1 + sh) * cell + offZ;
                        vis = true;
                        if (cull) {
                            if (hole > 0f && x0 > -hole && x1 < hole && z0 > -hole && z1 < hole) vis = false; // inside finer area
                            if (vis && useMask && !high && li <= 2 && maskCovers(mask, camX, camZ, x0, x1, z0, z1)) vis = false; // vanilla covers it
                            if (vis) {
                                float nx = x0 > 0f ? x0 : (x1 < 0f ? -x1 : 0f);
                                float nz = z0 > 0f ? z0 : (z1 < 0f ? -z1 : 0f);
                                if (nx * nx + nz * nz > far * far) vis = false; // beyond far distance
                                if (Math.max(nx, nz) > outer) vis = false;       // beyond this band's outer edge
                            }
                            if (vis && !fi.testAab(x0, minY, z0, x1, maxY, z1)) vis = false; // outside the view
                        }
                    }
                    if (vis) {
                        if (run < 0) run = t;
                    } else if (run >= 0) {
                        GL11.glDrawElements(GL11.GL_TRIANGLES, ts[t] - ts[run], GL11.GL_UNSIGNED_INT,
                                (long) ts[run] * 4L);
                        run = -1;
                    }
                }
            }
        } finally {
            if (overlay) s.overlay.end();
            GL30.glBindVertexArray(0);
            GL20.glUseProgram(prevProgram);
            if (overlay) {
                GlStateManager._activeTexture(GL13.GL_TEXTURE3);
                GlStateManager._bindTexture(prevTex3);
            }
            if (lmId != 0) {
                GlStateManager._activeTexture(GL13.GL_TEXTURE4);
                GlStateManager._bindTexture(prevTex4);
            }
            GlStateManager._activeTexture(GL13.GL_TEXTURE2);
            GlStateManager._bindTexture(prevTex2);
            GlStateManager._activeTexture(GL13.GL_TEXTURE1);
            GlStateManager._bindTexture(prevTex1);
            GlStateManager._activeTexture(GL13.GL_TEXTURE0);
            if (prevDraw != null) GL20.glDrawBuffers(prevDraw);
            VertexBuffer.unbind();
            RenderSystem.enableCull();
            RenderSystem.depthFunc(GL11.GL_LEQUAL);
        }
    }

    public void delete() {
        if (progDepth != 0) GL20.glDeleteProgram(progDepth);
        if (progPlain != 0) GL20.glDeleteProgram(progPlain);
        if (vao != 0) GL30.glDeleteVertexArrays(vao);
        if (vaoB != 0) GL30.glDeleteVertexArrays(vaoB);
        if (vboB != 0) GL15.glDeleteBuffers(vboB);
        if (eboB != 0) GL15.glDeleteBuffers(eboB);
        vaoB = vboB = eboB = 0;
        blockyBuilt = false;
        if (vbo != 0) GL15.glDeleteBuffers(vbo);
        if (ebo != 0) GL15.glDeleteBuffers(ebo);
        program = progDepth = progPlain = vao = vbo = ebo = 0;
    }
}
