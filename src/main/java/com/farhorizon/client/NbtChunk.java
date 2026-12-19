package com.farhorizon.client;

import com.mojang.serialization.Codec;
import net.minecraft.core.Holder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;

/** A chunk read straight from the save (already upgraded to the current data version). Sections decode lazily. */
final class NbtChunk implements BlockSource {
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();

    private final CompoundTag[] sec;
    private final Object[] blocks, biomes;
    private final boolean[] blocksDone, biomesDone;
    private final int minSection, count;
    private final Codec<PalettedContainer<BlockState>> blockCodec;
    private final Codec<PalettedContainerRO<Holder<Biome>>> biomeCodec;
    private final Biome fallbackBiome;
    private int topIndex = -1;

    NbtChunk(CompoundTag tag, int minSection, int count, Codec<PalettedContainer<BlockState>> blockCodec,
             Codec<PalettedContainerRO<Holder<Biome>>> biomeCodec, Biome fallbackBiome) {
        this.minSection = minSection;
        this.count = count;
        this.blockCodec = blockCodec;
        this.biomeCodec = biomeCodec;
        this.fallbackBiome = fallbackBiome;
        this.sec = new CompoundTag[count];
        this.blocks = new Object[count];
        this.biomes = new Object[count];
        this.blocksDone = new boolean[count];
        this.biomesDone = new boolean[count];
        ListTag list = tag.getList("sections", 10);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag s = list.getCompound(i);
            int idx = s.getByte("Y") - minSection;
            if (idx >= 0 && idx < count && s.contains("block_states", 10)) {
                sec[idx] = s;
                if (idx > topIndex) topIndex = idx;
            }
        }
    }

    boolean isEmpty() {
        return topIndex < 0;
    }

    /** Y of the highest block that can exist in a stored section. */
    int topY() {
        return (minSection + topIndex) * 16 + 15;
    }

    @Override
    @SuppressWarnings("unchecked")
    public BlockState get(int x, int y, int z) {
        int idx = (y >> 4) - minSection;
        if (idx < 0 || idx >= count || sec[idx] == null) return AIR;
        if (!blocksDone[idx]) {
            blocksDone[idx] = true;
            blocks[idx] = blockCodec.parse(NbtOps.INSTANCE, sec[idx].getCompound("block_states")).result().orElse(null);
        }
        PalettedContainer<BlockState> pc = (PalettedContainer<BlockState>) blocks[idx];
        return pc == null ? AIR : pc.get(x & 15, y & 15, z & 15);
    }

    @Override
    @SuppressWarnings("unchecked")
    public Biome biome(int x, int y, int z) {
        int idx = (y >> 4) - minSection;
        if (idx < 0 || idx >= count || sec[idx] == null || !sec[idx].contains("biomes", 10)) return fallbackBiome;
        if (!biomesDone[idx]) {
            biomesDone[idx] = true;
            biomes[idx] = biomeCodec.parse(NbtOps.INSTANCE, sec[idx].getCompound("biomes")).result().orElse(null);
        }
        PalettedContainerRO<Holder<Biome>> pc = (PalettedContainerRO<Holder<Biome>>) biomes[idx];
        return pc == null ? fallbackBiome : pc.get((x & 15) >> 2, (y & 15) >> 2, (z & 15) >> 2).value();
    }
}
