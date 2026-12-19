package com.farhorizon.client;

import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;

/** Read access to blocks/biomes of one chunk, implemented for loaded client chunks and for chunk NBT from disk. */
public interface BlockSource {
    BlockState get(int x, int y, int z);

    Biome biome(int x, int y, int z);
}
