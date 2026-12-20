package com.farhorizon.client;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.io.InputStream;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * Real block colors: the average of the block's actual texture (top or side face), multiplied by the biome tint
 * for grass and leaves. Results are cached per block state. Safe to call from worker threads.
 */
public final class LodColors {
    // cache indexed by block state id (no per-call key allocation, lock-free reads)
    private static volatile int[][] UP = new int[0][];
    private static volatile int[][] SIDE = new int[0][];

    private LodColors() {}

    /** @return {rgb, tintIndex} */
    private static int[] sample(BlockState st, Direction dir) {
        boolean up = dir == Direction.UP;
        int id = Block.getId(st);
        int[][] arr = up ? UP : SIDE;
        int[] v = id >= 0 && id < arr.length ? arr[id] : null;
        if (v != null) return v;
        v = compute(st, dir);
        if (id < 0) return v;
        synchronized (LodColors.class) {
            int[][] a = up ? UP : SIDE;
            if (id >= a.length) {
                a = Arrays.copyOf(a, Math.max(id + 1, a.length * 2 + 64));
                if (up) UP = a;
                else SIDE = a;
            }
            a[id] = v;
        }
        return v;
    }

    private static int[] compute(BlockState st, Direction dir) {
        int fallback = st.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).col & 0xFFFFFF;
        try {
            Minecraft mc = Minecraft.getInstance();
            BakedModel model = mc.getBlockRenderer().getBlockModelShaper().getBlockModel(st);
            RandomSource rnd = RandomSource.create(42L);
            TextureAtlasSprite sprite = null;
            int tint = -1;
            List<BakedQuad> qs = model.getQuads(st, dir, rnd);
            BakedQuad pick = qs.isEmpty() ? null : qs.get(0);
            if (pick == null) {
                for (BakedQuad q : model.getQuads(st, null, rnd)) {
                    if (q.getDirection() == dir) {
                        pick = q;
                        break;
                    }
                }
            }
            if (pick != null) {
                sprite = pick.getSprite();
                tint = pick.getTintIndex();
            }
            if (sprite == null) sprite = model.getParticleIcon();
            int rgb = average(mc, sprite);
            return new int[]{rgb < 0 ? fallback : rgb, tint};
        } catch (Throwable t) {
            return new int[]{fallback, -1};
        }
    }

    /** Average color of the first frame of a block texture, or -1 if it can't be read. */
    private static int average(Minecraft mc, TextureAtlasSprite sprite) {
        try {
            ResourceLocation n = sprite.contents().name();
            ResourceLocation path = new ResourceLocation(n.getNamespace(), "textures/" + n.getPath() + ".png");
            Optional<Resource> res = mc.getResourceManager().getResource(path);
            if (res.isEmpty()) return -1;
            try (InputStream in = res.get().open(); NativeImage img = NativeImage.read(in)) {
                int w = img.getWidth(), h = Math.min(img.getHeight(), w); // first frame of animated textures
                long sr = 0, sg = 0, sb = 0, cnt = 0;
                for (int y = 0; y < h; y++) {
                    for (int x = 0; x < w; x++) {
                        int c = img.getPixelRGBA(x, y); // ABGR
                        if ((c >>> 24) < 16) continue;
                        sr += c & 255;
                        sg += (c >> 8) & 255;
                        sb += (c >> 16) & 255;
                        cnt++;
                    }
                }
                if (cnt == 0) return -1;
                return (int) ((sr / cnt) << 16 | (sg / cnt) << 8 | (sb / cnt));
            }
        } catch (Throwable t) {
            return -1;
        }
    }

    private static int mul(int a, int b) {
        int r = (((a >> 16) & 255) * ((b >> 16) & 255)) / 255;
        int g = (((a >> 8) & 255) * ((b >> 8) & 255)) / 255;
        int bl = ((a & 255) * (b & 255)) / 255;
        return (r << 16) | (g << 8) | bl;
    }

    private static int tint(BlockState st, Biome biome, int x, int z) {
        if (st.is(Blocks.GRASS_BLOCK)) return biome.getGrassColor(x, z) & 0xFFFFFF;
        if (st.is(BlockTags.LEAVES)) {
            if (st.is(Blocks.SPRUCE_LEAVES)) return 0x619961;
            if (st.is(Blocks.BIRCH_LEAVES)) return 0x80A755;
            return biome.getFoliageColor() & 0xFFFFFF;
        }
        return 0xFFFFFF;
    }

    /** Biome water tint as it really looks from afar (the raw tint is much brighter than the water texture). */
    public static int water(Biome biome) {
        int c = biome.getWaterColor() & 0xFFFFFF;
        return mul(c, 0xBFC7D9);
    }

    public static int mix(int a, int b, float t) {
        int r = Math.round(((a >> 16) & 255) * (1f - t) + ((b >> 16) & 255) * t);
        int g = Math.round(((a >> 8) & 255) * (1f - t) + ((b >> 8) & 255) * t);
        int bl = Math.round((a & 255) * (1f - t) + (b & 255) * t);
        return (r << 16) | (g << 8) | bl;
    }

    public static int top(BlockState st, Biome biome, int x, int z) {
        int[] s = sample(st, Direction.UP);
        return s[1] >= 0 ? mul(s[0], tint(st, biome, x, z)) : s[0];
    }

    public static int side(BlockState st, Biome biome, int x, int z) {
        int[] s = sample(st, Direction.NORTH);
        return s[1] >= 0 ? mul(s[0], tint(st, biome, x, z)) : s[0];
    }
}
