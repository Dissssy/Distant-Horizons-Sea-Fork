package com.seibel.distanthorizons.common.wrappers.worldGeneration.mimicObject;

#if MC_VER <= MC_26_2_0

/** this only works for MC 26.3 and newer */
public class RoughHeightChunkGenerator { }

#else

import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

#if MC_VER <= MC_26_3_0
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.biome.BiomeManager;
#else
import net.minecraft.world.level.levelgen.NoiseColumn;
import java.util.function.BiConsumer;
#endif

/**
 * Wraps another chunk generator, replacing its height logic. <br>
 * MC's structures look up hundreds of heights, which is very slow when using MC's own generator. <br><br>
 * 
 * This can only be used to look up terrain information, not to generate chunks.
 */
public class RoughHeightChunkGenerator extends ChunkGenerator
{
	private final ChunkGenerator parent;
	private final RoughWorldGenLevel.IHeightGetter heightGetter;
	
	
	
	//=============//
	// constructor //
	//=============//
	
	public RoughHeightChunkGenerator(ChunkGenerator parent, RoughWorldGenLevel.IHeightGetter heightGetter)
	{
		super(parent.getBiomeSource());
		this.parent = parent;
		this.heightGetter = heightGetter;
	}
	
	
	
	//=========//
	// heights //
	//=========//
	//region
	
	private int getRoughHeight(int blockX, int blockZ, Heightmap.Types type)
	{
		int terrainHeight = this.heightGetter.getHeight(blockX, blockZ);
		boolean ignoreWater = (type == Heightmap.Types.OCEAN_FLOOR || type == Heightmap.Types.OCEAN_FLOOR_WG);
		return ignoreWater ? terrainHeight : Math.max(terrainHeight, this.getSeaLevel());
	}
	
	#if MC_VER <= MC_26_3_0
	@Override
	public int getBaseHeight(int blockX, int blockZ, Heightmap.Types type, LevelHeightAccessor heightAccessor, RandomState randomState) 
	{ return this.getRoughHeight(blockX, blockZ, type); }
	#endif
	
	@Override
	public int getFirstFreeHeight(int blockX, int blockZ, Heightmap.Types type, LevelHeightAccessor heightAccessor, RandomState randomState) 
	{ return this.getRoughHeight(blockX, blockZ, type); }
	
	@Override
	public int getFirstOccupiedHeight(int blockX, int blockZ, Heightmap.Types type, LevelHeightAccessor heightAccessor, RandomState randomState) 
	{ return this.getRoughHeight(blockX, blockZ, type) - 1; }
	
	//endregion
	
	
	
	//==================//
	// parent functions //
	//==================//
	//region
	
	@Override
	public NoiseColumn getBaseColumn(int blockX, int blockZ, LevelHeightAccessor heightAccessor, RandomState randomState) 
	{ return this.parent.getBaseColumn(blockX, blockZ, heightAccessor, randomState); }
	
	@Override
	public Optional<Identifier> getTypeNameForDataFixer() { return this.parent.getTypeNameForDataFixer(); }
	@Override
	public int getGenDepth() { return this.parent.getGenDepth(); }
	@Override
	public int getSeaLevel() { return this.parent.getSeaLevel(); }
	@Override
	public int getMinY() { return this.parent.getMinY(); }
	
	//endregion
	
	
	
	//=============//
	// unsupported //
	//=============//
	//region
	
	@Override
	protected MapCodec<? extends ChunkGenerator> codec() { throw new UnsupportedOperationException(); }
	
	@Override
	public void spawnOriginalMobs(WorldGenRegion region) { throw new UnsupportedOperationException(); }
	
	#if MC_VER <= MC_26_3_0
	@Override
	public CompletableFuture<ChunkAccess> buildTerrain(
		ChunkAccess chunk, Blender blender, RandomState randomState, StructureManager structureManager,
		BiomeManager biomeManager, WorldGenRegion region, Set<Holder<Biome>> possibleBiomes)
	{ throw new UnsupportedOperationException(); }
	
	@Override
	public void addDebugScreenInfo(List<String> result, RandomState randomState, BlockPos pos, SamplerContext context) { }
	#else
	@Override
	public CompletableFuture<ChunkAccess> buildTerrain(
		ChunkAccess chunk, Blender blender, RandomState randomState, StructureManager structureManager,
		WorldGenRegion region, Set<Holder<Biome>> possibleBiomes)
	{ throw new UnsupportedOperationException(); }
	
	@Override
	public void addDebugScreenInfo(BiConsumer<String, String> output, RandomState randomState, BlockPos pos, SamplerContext context) { }
	#endif
	
	//endregion
	
	
	
}
#endif
