package com.seibel.distanthorizons.common.wrappers.worldGeneration;

#if MC_VER <= MC_1_18_2

/** 
 * this generator only works for MC 1.19.2 and newer
 * since the older versions don't have the necessary 
 * "RandomState" and "DensityFunction" MC objects needed 
 */
public class DhRoughSurfaceGenerator { }

#else

import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiDistantGeneratorMode;
import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiWorldGenerationStep;
import com.seibel.distanthorizons.api.objects.data.DhApiTerrainDataPoint;
import com.seibel.distanthorizons.api.objects.data.IDhApiFullDataSource;
import com.seibel.distanthorizons.common.wrappers.block.BiomeWrapper;
import com.seibel.distanthorizons.common.wrappers.block.BlockStateWrapper;
import com.seibel.distanthorizons.common.wrappers.world.ServerLevelWrapper;
import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.core.logging.DhLogger;
import com.seibel.distanthorizons.core.logging.DhLoggerBuilder;
import com.seibel.distanthorizons.core.pos.DhChunkPos;
import com.seibel.distanthorizons.core.pos.blockPos.DhBlockPos2D;
import com.seibel.distanthorizons.core.util.LodUtil;
import com.seibel.distanthorizons.core.util.objects.pooling.PhantomArrayList.PhantomArrayListCheckout;
import com.seibel.distanthorizons.core.util.objects.pooling.PhantomArrayList.PhantomArrayListPool;
import com.seibel.distanthorizons.core.wrapperInterfaces.block.IBlockStateWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.chunk.IChunkWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IBiomeWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.ILevelWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IServerLevelWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.worldGeneration.IRoughGenerator;
import com.seibel.distanthorizons.coreapi.util.BitShiftUtil;
import com.seibel.distanthorizons.coreapi.util.MathUtil;
import it.unimi.dsi.fastutil.longs.LongArrayList;

import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.*;

import org.jetbrains.annotations.Nullable;

import javax.annotation.WillNotClose;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

#if MC_VER <= MC_26_2_0
import net.minecraft.world.level.levelgen.DensityFunction;
#else
import com.seibel.distanthorizons.common.wrappers.worldGeneration.mimicObject.RoughWorldGenLevel;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
#endif

public class DhRoughSurfaceGenerator implements IRoughGenerator
{
	public static final DhLogger LOGGER = new DhLoggerBuilder()
			.name("LOD World Gen - Rough Surface")
			.fileLevelConfig(Config.Common.Logging.logWorldGenEventToFile)
			.build();
	
	
	
	private final IServerLevelWrapper serverLevelWrapper;
	
	private static final PhantomArrayListPool ARRAY_LIST_POOL = new PhantomArrayListPool("TestWorldGen");
	
	/**
	 * how far below the candidate height to check.
	 * By default MC samples noise on a 4x8x4 grid (source: BuilderB0y),
	 * so sampling 8 and 8x2 points down respectively should give us
	 * a pretty good guess if the datapoint is a small floating island or not. <br><br>
	 * 
	 * Should be sorted smallest to largest.
	 */
	private static final int[] SANITY_CHECK_DEPTHS = { 4, 8, 16 };
	private static final int[] SANITY_CHECK_HEIGHTS = { 4, 8, 16, 32 };
	
	/** when marching down the world, this is how many blocks we should step at a time */
	private static final int MARCH_STEP = 8;
	
	private static final long NO_HEIGHT_GENERATED = Long.MIN_VALUE;
	private static final int NO_WATER_HEIGHT = Integer.MIN_VALUE;
	
	/** 
	 * Structures won't be generated for detail levels above this. <br>
	 * Each request covers 4x the area of the previous detail level, 
	 * so above this point finding structures takes longer than generating the terrain (3 is about 2x, 4 is about 6x) 
	 * and most buildings are only 1 or 2 columns wide.
	 */
	private static final byte MAX_STRUCTURE_DETAIL_LEVEL = 2;
	
	/** 
	 * Detail levels above this use {@link RoughTreeGenerator#getCanopy} 
	 * instead of running MC's tree generation for every chunk. <br>
	 * MC's tree generation is about 1ms per chunk, so using it for detail level 1 would make requests about 3x slower,
	 * where re-using the canopy is almost free.
	 */
	private static final byte MAX_REAL_TREE_DETAIL_LEVEL = 0;
	/** canopy trees can't be placed in water deeper than this, MC allows some swamp trees to be in shallow water */
	private static final int MAX_CANOPY_WATER_DEPTH = 2;
	
	/** measured in blocks */
	private static final int MAX_UNDERWATER_HEIGHT_DEVIATION = 8;
	
	
	// commonly used blocks cached for quick access
	private final IBlockStateWrapper waterBlock;
	private final IBlockStateWrapper iceBlock;
	private final IBlockStateWrapper snowBlock;
	
	private final GenParams genParams;
	
	/** 
	 * I'd be nice to have this static so we could re-use data across worlds.
	 * However, we don't know what settings each world will have, so
	 * this information may not be valid and should be re-generated.
	 */
	private final ConcurrentHashMap<IBiomeWrapper, BlockCountPair> biomeToBlockWrapper = new ConcurrentHashMap<>();
	
	
	
	//=============//
	// constructor //
	//=============//
	//region
	
	public DhRoughSurfaceGenerator(IServerLevelWrapper serverLevelWrapper, DhChunkGenerator dhChunkGenerator)
	{
		this.serverLevelWrapper = serverLevelWrapper;
		
		this.waterBlock = BlockStateWrapper.getWaterBlockStateWrapper(this.serverLevelWrapper);
		this.iceBlock = BlockStateWrapper.getIceBlockStateWrapper(this.serverLevelWrapper);
		this.snowBlock = BlockStateWrapper.getSnowBlockStateWrapper(this.serverLevelWrapper);
		
		this.genParams = new GenParams(dhChunkGenerator, this.serverLevelWrapper);
	}
	
	//endregion
	
	
	
	//============//
	// generation //
	//============//
	//region
	
	@Override
	public void generateSurface(
		int chunkPosMinX, int chunkPosMinZ,
		int posX, int posZ, byte detailLevel,
		IDhApiFullDataSource pooledFullDataSource,
		EDhApiDistantGeneratorMode generatorMode,
		Consumer<IDhApiFullDataSource> resultConsumer)
	{
		ArrayList<DhApiTerrainDataPoint> apiDataPoints = new ArrayList<>();
		int width = pooledFullDataSource.getWidthInDataColumns();
		
		this.genParams.createThreadLocals();

		try(PhantomArrayListCheckout checkout = ARRAY_LIST_POOL.checkoutLongArrays(3))
		{
			// we could probably get away with an int or short array,
			// but the checkout didn't handle int arrays at the time of writing
			// and I wanted to make sure we didn't hit any issues
			LongArrayList heightmap = checkout.getLongArray(0, width * width);
			LongArrayList tempHeightmap = checkout.getLongArray(1, width * width);
			LongArrayList tempNeighborHeights = checkout.getLongArray(2, 8); // 3x3 minus the center
			
			
			
			//=====================//
			// find surface height //
			//=====================//
			//region
			
			// clear old height
			for (int x = 0; x < width; x++)
			{
				for (int z = 0; z < width; z++)
				{
					heightmap.set(x + width * z, NO_HEIGHT_GENERATED);
				}
			}
			
			// only generate heights for 1 in 4 columns
			// to significantly speed up the process
			// the in-between columns will be averaged from the generated data.
			for (int x = 0; x < width; x+=2)
			{
				for (int z = 0; z < width; z+=2)
				{
					// convert to block pos
					int blockX = chunkPosMinX * 16 + (x * BitShiftUtil.powerOfTwo(detailLevel));
					int blockZ = chunkPosMinZ * 16 + (z * BitShiftUtil.powerOfTwo(detailLevel));
					
					int maxHeight = findSurfaceHeight(this.genParams, this.serverLevelWrapper, blockX, blockZ);
					maxHeight -= this.serverLevelWrapper.getMinHeight(); // convert to level relative position
					
					heightmap.set(x + width * z, maxHeight);
				}
			}
			
			// necessary to clean up random water pockets on the surface
			smoothUnderwaterSpikes(width, 
				heightmap, 
				tempHeightmap, tempNeighborHeights,
				this.genParams.relativeSeaLevel,
				MAX_UNDERWATER_HEIGHT_DEVIATION);
			
			// interp heights
			for (int x = 0; x < width; x++)
			{
				for (int z = 0; z < width; z++)
				{
					long maxHeightLong = heightmap.getLong(x + width * z);
					if (maxHeightLong == NO_HEIGHT_GENERATED)
					{
						maxHeightLong = interpHeightFromAdjacentValues(x, z, width, heightmap);
						heightmap.set(x + width * z, maxHeightLong);
					}
				}
			}
			
			//endregion
			
			
			
			//=====================//
			// populate datasource //
			//=====================//
			//region
			
			// shared by every column in this request so climate noise can be re-used
			IBiomeGetter biomeGetter = createBiomeGetter(this.genParams);
			int levelMinHeight = this.serverLevelWrapper.getMinHeight();
			
			#if MC_VER > MC_26_2_0
			RoughSurfaceBlockFinder.Request surfaceBlockRequest = this.tryCreateSurfaceBlockRequest();
			IBlockStateWrapper previousSurfaceBlock = null;
			
			List<RoughStructure> structures = this.getStructures(chunkPosMinX, chunkPosMinZ, width, detailLevel);
			Long2ObjectOpenHashMap<RoughBlockColumn> treeColumns = this.generateTrees(
				chunkPosMinX, chunkPosMinZ, width, detailLevel, 
				heightmap, biomeGetter, structures);
			#endif
			
			for (int x = 0; x < width; x++)
			{
				for (int z = 0; z < width; z++)
				{
					// convert to block pos
					int blockX = chunkPosMinX * LodUtil.CHUNK_WIDTH + (x * BitShiftUtil.powerOfTwo(detailLevel));
					int blockZ = chunkPosMinZ * LodUtil.CHUNK_WIDTH + (z * BitShiftUtil.powerOfTwo(detailLevel));
					
					
					// surface height
					int surfaceHeight = (int) heightmap.getLong(x + width * z);
					#if MC_VER > MC_26_2_0
					for (int i = 0; i < structures.size(); i++)
					{
						RoughBlockColumn structureColumn = structures.get(i).getColumn(blockX, blockZ);
						if (structureColumn != null)
						{
							surfaceHeight = structureColumn.terrainHeight - levelMinHeight;
						}
						else
						{
							// flatten the ground around buildings
							surfaceHeight = structures.get(i).getAdjustedTerrainHeight(blockX, blockZ, surfaceHeight + levelMinHeight) - levelMinHeight;
						}
					}
					#endif
					
					// water height
					int waterHeight = NO_WATER_HEIGHT;
					if (surfaceHeight < this.genParams.relativeSeaLevel)
					{
						// if the surface is 
						waterHeight = this.genParams.relativeSeaLevel;
					}
					
					
					// biome
					Holder<Biome> biomeHolder = getBiomeAtBlockPos(
						biomeGetter,
						blockX,
						surfaceHeight + levelMinHeight, // convert from level relative to block position
						blockZ);
					IBiomeWrapper biomeWrapper = BiomeWrapper.getBiomeWrapper(biomeHolder, this.serverLevelWrapper);
					
					
					// surface block
					IBlockStateWrapper surfaceBlock;
					#if MC_VER > MC_26_2_0
					if (surfaceBlockRequest != null)
					{
						surfaceBlockRequest.findSurfaceBlock(
							biomeHolder,
							blockX, blockZ,
							surfaceHeight + levelMinHeight,
							(waterHeight != NO_WATER_HEIGHT) ? (waterHeight + levelMinHeight) : RoughSurfaceBlockFinder.NO_WATER_HEIGHT,
							getSurfaceGradient(heightmap, width, detailLevel, x, z, /*alongX*/ true),
							getSurfaceGradient(heightmap, width, detailLevel, x, z, /*alongX*/ false));
						
						// the surface may have been lowered and/or covered with water
						surfaceHeight = surfaceBlockRequest.surfaceHeight - levelMinHeight;
						if (surfaceBlockRequest.waterHeight != RoughSurfaceBlockFinder.NO_WATER_HEIGHT)
						{
							waterHeight = surfaceBlockRequest.waterHeight - levelMinHeight;
						}
						
						// adjacent columns often have the same block
						surfaceBlock = BlockStateWrapper.fromBlockState(surfaceBlockRequest.blockState, this.serverLevelWrapper, previousSurfaceBlock);
						previousSurfaceBlock = surfaceBlock;
					}
					else
					#endif
					{
						surfaceBlock = this.getSurfaceBlockState(
							biomeWrapper,
							blockX, blockZ);
					}
					
					
					// snow/ice
					#if MC_VER <= MC_26_2_0
					boolean isFrozen = biomeWrapper.isColdBiome();
					#else
					boolean isFrozen = this.isColumnFrozen(
						biomeHolder, surfaceBlock,
						blockX, blockZ,
						surfaceHeight, waterHeight);
					#endif
					
					
					// populate datasource
					this.populateApiDataPoints(
						apiDataPoints, 
						waterHeight, surfaceHeight, 
						isFrozen, surfaceBlock, biomeWrapper, 
						this.genParams.relativeMaxHeight);
					
					
					// trees and structures
					#if MC_VER > MC_26_2_0
					if (treeColumns != null)
					{
						RoughBlockColumn treeColumn = treeColumns.get(ChunkPos.pack(blockX, blockZ));
						if (treeColumn != null)
						{
							apiDataPoints = this.addBlocksToDataPoints(apiDataPoints, treeColumn, 0, waterHeight, biomeWrapper);
						}
					}
					else if (surfaceBlockRequest != null
						&& canSupportCanopy(surfaceBlockRequest.blockState)
						&& !hasStructureBlocks(structures, blockX, blockZ)
						&& (waterHeight == NO_WATER_HEIGHT || waterHeight - surfaceHeight <= MAX_CANOPY_WATER_DEPTH))
					{
						RoughBlockColumn treeColumn = this.getCanopyColumn(biomeHolder, blockX, blockZ);
						if (treeColumn != null)
						{
							int heightOffset = (surfaceHeight + levelMinHeight) - RoughTreeGenerator.Canopy.GROUND_HEIGHT;
							apiDataPoints = this.addBlocksToDataPoints(apiDataPoints, treeColumn, heightOffset, waterHeight, biomeWrapper);
						}
					}
					
					for (int i = 0; i < structures.size(); i++)
					{
						RoughBlockColumn structureColumn = structures.get(i).getColumn(blockX, blockZ);
						if (structureColumn != null)
						{
							apiDataPoints = this.addBlocksToDataPoints(apiDataPoints, structureColumn, 0, waterHeight, biomeWrapper);
						}
					}
					
					if (isFrozen)
					{
						this.addSnowToTopBlock(apiDataPoints);
					}
					#endif
					
					pooledFullDataSource.setApiDataPointColumn(x, z, EDhApiWorldGenerationStep.SURFACE, apiDataPoints);
				}
			}
		}
		finally
		{
			this.genParams.removeThreadLocals();
		}
		
		//endregion
		
		resultConsumer.accept(pooledFullDataSource);
	}
	private void populateApiDataPoints(
		ArrayList<DhApiTerrainDataPoint> apiDataPoints, 
		int waterHeight, int surfaceHeight, 
		boolean isFrozen, 
		IBlockStateWrapper surfaceBlock, IBiomeWrapper biomeWrapper, 
		int relativeMaxHeight)
	{
		// clear the pooled array before we start populating it
		apiDataPoints.clear();
		
		
		// surface light
		int surfaceSkyLight = LodUtil.MAX_MC_LIGHT;
		if (waterHeight != NO_WATER_HEIGHT)
		{
			surfaceSkyLight -= (waterHeight - surfaceHeight);
			if (surfaceSkyLight < LodUtil.MIN_MC_LIGHT)
			{
				surfaceSkyLight = LodUtil.MIN_MC_LIGHT;
			}
		}
		else
		{
			// uncovered surface blocks use snow in cold areas
			if (isFrozen)
			{
				surfaceBlock = this.snowBlock;
			}
		}
		
		
		// surface
		if (surfaceHeight != 0) // will be 0 the column is only air (ie The End)
		{
			apiDataPoints.add(DhApiTerrainDataPoint.create((byte) 0, surfaceBlock.getLightEmission(), surfaceSkyLight, 0, surfaceHeight,
				surfaceBlock, biomeWrapper));
		}
		
		
		// water
		if (waterHeight != NO_WATER_HEIGHT)
		{
			if (isFrozen)
			{
				int waterHeightDiff = (waterHeight - surfaceHeight);
				if (waterHeightDiff >= 2)
				{
					// under-ice water
					apiDataPoints.add(DhApiTerrainDataPoint.create((byte) 0, 0, LodUtil.MAX_MC_LIGHT - 1, surfaceHeight, waterHeight - 1,
						this.waterBlock, biomeWrapper));
					
					// surface ice
					apiDataPoints.add(DhApiTerrainDataPoint.create((byte) 0, 0, LodUtil.MAX_MC_LIGHT, waterHeight - 1, waterHeight,
						this.iceBlock, biomeWrapper));
				}
				else if (waterHeightDiff == 1)
				{
					// ice 
					apiDataPoints.add(DhApiTerrainDataPoint.create((byte) 0, 0, LodUtil.MAX_MC_LIGHT, surfaceHeight, waterHeight,
						this.iceBlock, biomeWrapper));
				}
			}
			else
			{
				apiDataPoints.add(DhApiTerrainDataPoint.create((byte) 0, 0, LodUtil.MAX_MC_LIGHT, surfaceHeight, waterHeight,
					this.waterBlock, biomeWrapper));
			}
			
			
			// update the surface height for the air step
			surfaceHeight = waterHeight;
		}
		
		
		// air to world height
		apiDataPoints.add(DhApiTerrainDataPoint.create((byte) 0, 0, LodUtil.MAX_MC_LIGHT, surfaceHeight, relativeMaxHeight,
			BlockStateWrapper.AIR, biomeWrapper));
	}
	
	
	#if MC_VER > MC_26_2_0
	private List<RoughStructure> getStructures(int chunkPosMinX, int chunkPosMinZ, int width, byte detailLevel)
	{
		RoughStructureGenerator structureGenerator = this.genParams.structureGenerator;
		if (structureGenerator == null
			|| detailLevel > MAX_STRUCTURE_DETAIL_LEVEL)
		{
			return Collections.emptyList();
		}
		
		int minBlockX = chunkPosMinX * 16;
		int minBlockZ = chunkPosMinZ * 16;
		int blockWidth = width * BitShiftUtil.powerOfTwo(detailLevel);
		return structureGenerator.getStructures(
			minBlockX, minBlockZ,
			minBlockX + blockWidth - 1, minBlockZ + blockWidth - 1);
	}
	
	/** @return null if {@link RoughTreeGenerator#getCanopy} should be used instead */
	@Nullable
	private Long2ObjectOpenHashMap<RoughBlockColumn> generateTrees(
		int chunkPosMinX, int chunkPosMinZ, int width, byte detailLevel,
		LongArrayList heightmap, IBiomeGetter biomeGetter, List<RoughStructure> structures)
	{
		RoughTreeGenerator treeGenerator = this.genParams.treeGenerator;
		RoughSurfaceBlockFinder.Request groundRequest = this.tryCreateSurfaceBlockRequest();
		if (treeGenerator == null
			|| groundRequest == null
			|| detailLevel > MAX_REAL_TREE_DETAIL_LEVEL)
		{
			return null;
		}
		
		int minBlockX = chunkPosMinX * 16;
		int minBlockZ = chunkPosMinZ * 16;
		int blocksPerColumn = BitShiftUtil.powerOfTwo(detailLevel);
		int blockWidth = width * blocksPerColumn;
		int levelMinHeight = this.serverLevelWrapper.getMinHeight();
		int seaLevel = this.genParams.chunkGenerator.getSeaLevel();
		
		// the heightmap doesn't include the trees just outside this LOD
		RoughHeightGrid outsideHeightGrid = new RoughHeightGrid(this.genParams.heightFinder::findSurfaceHeight, levelMinHeight);
		RoughWorldGenLevel.IHeightGetter heightGetter = (blockX, blockZ) ->
		{
			int relativeX = blockX - minBlockX;
			int relativeZ = blockZ - minBlockZ;
			int height;
			if (relativeX >= 0 && relativeX < blockWidth
				&& relativeZ >= 0 && relativeZ < blockWidth)
			{
				height = (int) heightmap.getLong((relativeX / blocksPerColumn) + width * (relativeZ / blocksPerColumn)) + levelMinHeight;
			}
			else
			{
				height = outsideHeightGrid.getHeight(blockX, blockZ);
			}
			
			for (int i = 0; i < structures.size(); i++)
			{
				height = structures.get(i).getAdjustedTerrainHeight(blockX, blockZ, height);
			}
			return height;
		};
		
		RoughWorldGenLevel level = new RoughWorldGenLevel(
			this.genParams.serverLevel, seaLevel, heightGetter,
			new WorldgenRandom(new XoroshiroRandomSource(0L)));
		level.setTreeSettings(
			biomeGetter::getNoiseBiome,
			(blockX, blockZ, surfaceHeight) ->
			{
				if (hasStructureBlocks(structures, blockX, blockZ))
				{
					// don't grow trees inside buildings
					return Blocks.STONE.defaultBlockState();
				}
				
				groundRequest.findSurfaceBlock(
					getBiomeAtBlockPos(biomeGetter, blockX, surfaceHeight, blockZ),
					blockX, blockZ, surfaceHeight,
					(surfaceHeight < seaLevel) ? seaLevel : RoughSurfaceBlockFinder.NO_WATER_HEIGHT,
					level.getTerrainHeight(blockX + 1, blockZ) - level.getTerrainHeight(blockX - 1, blockZ),
					level.getTerrainHeight(blockX, blockZ + 1) - level.getTerrainHeight(blockX, blockZ - 1));
				return groundRequest.blockState;
			});
		
		int widthInChunks = blockWidth / 16;
		treeGenerator.generateTrees(level,
			chunkPosMinX - 1, chunkPosMinZ - 1,
			chunkPosMinX + widthInChunks, chunkPosMinZ + widthInChunks);
		return RoughBlockColumn.createColumns(level);
	}
	
	@Nullable
	private RoughBlockColumn getCanopyColumn(Holder<Biome> biomeHolder, int blockX, int blockZ)
	{
		RoughTreeGenerator treeGenerator = this.genParams.treeGenerator;
		if (treeGenerator == null)
		{
			return null;
		}
		
		RoughTreeGenerator.Canopy canopy = treeGenerator.getCanopy(biomeHolder, (biome, groundX, groundZ, surfaceHeight) ->
		{
			// only called once per biome, so creating a new request each time isn't an issue
			RoughSurfaceBlockFinder.Request groundRequest = this.tryCreateSurfaceBlockRequest();
			if (groundRequest == null)
			{
				return Blocks.GRASS_BLOCK.defaultBlockState();
			}
			groundRequest.findSurfaceBlock(biome, groundX, groundZ, surfaceHeight, RoughSurfaceBlockFinder.NO_WATER_HEIGHT, 0, 0);
			return groundRequest.blockState;
		});
		return (canopy != null) ? canopy.getColumn(blockX, blockZ) : null;
	}
	private static boolean hasStructureBlocks(List<RoughStructure> structures, int blockX, int blockZ)
	{
		for (int i = 0; i < structures.size(); i++)
		{
			if (structures.get(i).getColumn(blockX, blockZ) != null)
			{
				return true;
			}
		}
		return false;
	}
	private static boolean canSupportCanopy(BlockState surfaceBlock)
	{
		return surfaceBlock.is(BlockTags.SUPPORTS_VEGETATION)
			|| surfaceBlock.is(Blocks.SNOW_BLOCK) // snowy mountains
			|| surfaceBlock.is(Blocks.POWDER_SNOW)
			|| surfaceBlock.is(Blocks.END_STONE); // chorus plants
	}
	
	/** 
	 * Replaces part of the given column with a tree or structure's blocks.
	 * 
	 * @param heightOffset added to each block's height
	 * @param terrainDataPoints must be sorted bottom to top without any gaps
	 * @return a new list, sorted bottom to top without any gaps
	 */
	private ArrayList<DhApiTerrainDataPoint> addBlocksToDataPoints(
		ArrayList<DhApiTerrainDataPoint> terrainDataPoints, RoughBlockColumn blockColumn, int heightOffset,
		int waterHeight, IBiomeWrapper biomeWrapper)
	{
		int levelMinHeight = this.serverLevelWrapper.getMinHeight();
		int[] heights = blockColumn.heights;
		
		ArrayList<DhApiTerrainDataPoint> newDataPoints = new ArrayList<>();
		int lastTopY = 0;
		IBlockStateWrapper blockStateWrapper = null;
		for (int i = 0; i < heights.length; )
		{
			// merge identical blocks
			int endIndex = i + 1;
			while (endIndex < heights.length
				&& heights[endIndex] == heights[endIndex - 1] + 1
				&& blockColumn.blockStates[endIndex] == blockColumn.blockStates[i])
			{
				endIndex++;
			}
			
			// clamped since moved blocks could go outside the level
			int bottomY = MathUtil.clamp(lastTopY, heights[i] + heightOffset - levelMinHeight, this.genParams.relativeMaxHeight);
			int topY = MathUtil.clamp(lastTopY, heights[endIndex - 1] + 1 + heightOffset - levelMinHeight, this.genParams.relativeMaxHeight);
			if (bottomY == topY)
			{
				i = endIndex;
				continue;
			}
			addClippedDataPoints(terrainDataPoints, newDataPoints, lastTopY, bottomY);
			
			// it gets darker underwater
			int skyLight = LodUtil.MAX_MC_LIGHT;
			if (waterHeight != NO_WATER_HEIGHT
				&& topY < waterHeight)
			{
				skyLight = Math.max(LodUtil.MIN_MC_LIGHT, LodUtil.MAX_MC_LIGHT - (waterHeight - topY));
			}
			
			blockStateWrapper = BlockStateWrapper.fromBlockState(blockColumn.blockStates[i], this.serverLevelWrapper, blockStateWrapper);
			newDataPoints.add(DhApiTerrainDataPoint.create((byte) 0, blockStateWrapper.getLightEmission(), skyLight, bottomY, topY,
				blockStateWrapper, biomeWrapper));
			
			lastTopY = topY;
			i = endIndex;
		}
		
		addClippedDataPoints(terrainDataPoints, newDataPoints, lastTopY, Integer.MAX_VALUE);
		return newDataPoints;
	}
	
	/** covers leaves, roofs, etc. the ground is handled separately */
	private void addSnowToTopBlock(ArrayList<DhApiTerrainDataPoint> dataPoints)
	{
		for (int i = dataPoints.size() - 1; i >= 0; i--)
		{
			DhApiTerrainDataPoint dataPoint = dataPoints.get(i);
			BlockState blockState = ((BlockStateWrapper) dataPoint.blockStateWrapper).blockState;
			if (blockState == null || blockState.isAir())
			{
				continue;
			}
			
			if (blockState.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
				&& !blockState.is(BlockTags.CANNOT_SUPPORT_SNOW_LAYER)
				&& dataPoint.blockStateWrapper != this.snowBlock)
			{
				int snowBottomY = dataPoint.topYBlockPos - 1;
				dataPoints.set(i, DhApiTerrainDataPoint.create(
					dataPoint.detailLevel, this.snowBlock.getLightEmission(), dataPoint.skyLightLevel, snowBottomY, dataPoint.topYBlockPos,
					this.snowBlock, dataPoint.biomeWrapper));
				if (dataPoint.bottomYBlockPos < snowBottomY)
				{
					dataPoints.add(i, DhApiTerrainDataPoint.create(
						dataPoint.detailLevel, dataPoint.blockLightLevel, dataPoint.skyLightLevel, dataPoint.bottomYBlockPos, snowBottomY,
						dataPoint.blockStateWrapper, dataPoint.biomeWrapper));
				}
			}
			return;
		}
	}
	
	/** adds the part of each input datapoint that's between the given heights */
	private static void addClippedDataPoints(
		ArrayList<DhApiTerrainDataPoint> inputDataPoints, ArrayList<DhApiTerrainDataPoint> outputDataPoints, 
		int minY, int maxY)
	{
		for (int i = 0; i < inputDataPoints.size(); i++)
		{
			DhApiTerrainDataPoint dataPoint = inputDataPoints.get(i);
			int bottomY = Math.max(dataPoint.bottomYBlockPos, minY);
			int topY = Math.min(dataPoint.topYBlockPos, maxY);
			if (bottomY < topY)
			{
				outputDataPoints.add(DhApiTerrainDataPoint.create(
					dataPoint.detailLevel, dataPoint.blockLightLevel, dataPoint.skyLightLevel, bottomY, topY,
					dataPoint.blockStateWrapper, dataPoint.biomeWrapper));
			}
		}
	}
	#endif
	
	private static long interpHeightFromAdjacentValues(int x, int z, int width, LongArrayList heightmap)
	{
		long maxHeightLong;
		
		int x0 = (x / 2) * 2;
		int z0 = (z / 2) * 2;
		// clamp to width - 2 since that's the last known column/row
		int x1 = Math.min(x0 + 2, width - 2);
		int z1 = Math.min(z0 + 2, width - 2);
		
		long h00 = heightmap.getLong(x0 + width * z0);
		long h10 = heightmap.getLong(x1 + width * z0);
		long h01 = heightmap.getLong(x0 + width * z1);
		long h11 = heightmap.getLong(x1 + width * z1);
		
		double xLerp = (x1 != x0) ? (double) (x - x0) / (x1 - x0) : 0.0;
		double zLerp = (z1 != z0) ? (double) (z - z0) / (z1 - z0) : 0.0;
		
		double top = h00 + (h10 - h00) * xLerp;
		double bottom = h01 + (h11 - h01) * xLerp;
		double interpolated = top + (bottom - top) * zLerp;
		
		maxHeightLong = Math.round(interpolated);
		return maxHeightLong;
	}
	
	/**
	 * Raises datapoints that are below sealevel and are significantly
	 * different from the surrounding area. <Br>
	 * This is done to fix issues where there are singular pockets of
	 * water on the surface that don't match the actual terrain.
	 *
	 * @param maxDeviation how far in blocks a datapoint's height can differ from its
	 *                      neighbors' median before it's considered a spike
	 */
	private static void smoothUnderwaterSpikes(
		int width, 
		LongArrayList heightmap, 
		LongArrayList tempHeightmap, LongArrayList neighborHeights,
		int relativeSeaLevel, int maxDeviation)
	{
		// snapshot the original heights so we don't accidentally
		// sample against modified data
		LongArrayList originalHeightmap = tempHeightmap; // rename for clarity
		originalHeightmap.clear();
		originalHeightmap.addAll(0, heightmap);
		
		neighborHeights.clear();
		
		for (int x = 0; x < width; x+=2)
		{
			for (int z = 0; z < width; z+=2)
			{
				long centerHeight = originalHeightmap.getLong(x + width * z);
				if (centerHeight == NO_HEIGHT_GENERATED)
				{
					// shouldn't happen
					// ignore anything that isn't generated
					continue;
				}
				
				if (centerHeight > relativeSeaLevel)
				{
					// Only worry about datapoints that drop below sea level.
					// Smoothing out datapoints above sea level makes things look too smooth.
					// But not smoothing datapoints below sea level cause sampling issues
					// with caves/divots where the surface goes below sea level.
					continue;
				}
				
				
				
				// get neighbors //
				//region
				
				int neighborCounts = 0;
				for (int diffX = -2; diffX <= 2; diffX += 2)
				{
					for (int diffZ = -2; diffZ <= 2; diffZ += 2)
					{
						if (diffX == 0 
							&& diffZ == 0)
						{
							// ignore the center
							continue;
						}
						
						int neighborX = x + diffX;
						int neighborZ = z + diffZ;
						if (neighborX < 0 || neighborX >= width 
							|| neighborZ < 0 || neighborZ >= width)
						{
							// ignore points outside the heightmap
							continue;
						}
						
						long neighborVal = originalHeightmap.getLong(neighborX + width * neighborZ);
						if (neighborVal == NO_HEIGHT_GENERATED)
						{
							// ignore ungenerated points
							// shouldn't happen
							continue;
						}
						
						neighborHeights.add(neighborVal);
						neighborCounts++;
					}
				}
				
				//endregion
				
				
				if (neighborCounts == 0)
				{
					// shouldn't happen, but just in case
					continue;
				}
				
				neighborHeights.sort(Long::compare);
				long medianHeight = neighborHeights.getLong(neighborCounts / 2);
				
				boolean centerIsLower = centerHeight < medianHeight;
				if (!centerIsLower)
				{
					// only raise lower positions, don't drop higher ones
					continue;
				}
				
				
				
				// Only change the center height if it's significantly different
				// to the surrounding median.
				long centerDeviation = Math.abs(centerHeight - medianHeight);
				if (centerDeviation > maxDeviation)
				{
					heightmap.set(x + width * z, medianHeight);
				}
			}
		}
	}
	
	//endregion
	
	
	
	//=====================//
	// block getting logic //
	//=====================//
	//region
	
	#if MC_VER > MC_26_2_0
	/** @return null if this world doesn't use MC's surface rules */
	@Nullable
	private RoughSurfaceBlockFinder.Request tryCreateSurfaceBlockRequest()
	{
		RoughSurfaceBlockFinder surfaceBlockFinder = this.genParams.surfaceBlockFinder;
		if (surfaceBlockFinder == null)
		{
			return null;
		}
		
		try
		{
			return surfaceBlockFinder.new Request();
		}
		catch (Exception e)
		{
			LOGGER.warn("Unable to use MC's surface rules, falling back to guessing the surface based on the biome. Error: [" + e.getMessage() + "].", e);
			this.genParams.surfaceBlockFinder = null;
			return null;
		}
	}
	
	/** 
	 * MC's surface rules expect the height difference between the blocks on either side of the target column.
	 * LOD columns are generally farther apart than that, so the difference has to be scaled down.
	 */
	private static int getSurfaceGradient(
		LongArrayList heightmap, int width, byte detailLevel, 
		int x, int z, boolean alongX)
	{
		int index = alongX ? x : z;
		int minIndex = Math.max(index - 1, 0);
		int maxIndex = Math.min(index + 1, width - 1);
		
		long minHeight = alongX ? heightmap.getLong(minIndex + width * z) : heightmap.getLong(x + width * minIndex);
		long maxHeight = alongX ? heightmap.getLong(maxIndex + width * z) : heightmap.getLong(x + width * maxIndex);
		
		double blockDistance = (maxIndex - minIndex) * (double) BitShiftUtil.powerOfTwo(detailLevel);
		return (int) Math.round((maxHeight - minHeight) * 2 / blockDistance);
	}
	#endif
	
	/**
	 * Guesses which block is most likely to be 
	 * the surface for a given biome. <br>
	 * May change as more chunks are generated.
	 */
	private IBlockStateWrapper getSurfaceBlockState(
		IBiomeWrapper desiredBiomeWrapper,
		int blockX, int blockZ)
	{
		// use the existing mapping if available
		BlockCountPair existingBlockCountPair = this.biomeToBlockWrapper.get(desiredBiomeWrapper);
		if (existingBlockCountPair != null)
		{
			return existingBlockCountPair.blockStateWrapper;
		}
		
		
		
		//=======================//
		// generate chunks to    //
		// determine the surface //
		// block                 //
		//=======================//
		//region
		
		AtomicReference<IBlockStateWrapper> fallbackBlockRef = new AtomicReference<IBlockStateWrapper>(null);
		
		HashMap<IBiomeWrapper, HashMap<IBlockStateWrapper, Integer>> biomeBlockCounts = new HashMap<>();
		{
			DhBlockPos2D centerBlockPos = new DhBlockPos2D(blockX, blockZ);
			DhChunkPos centerChunkPos = new DhChunkPos(centerBlockPos);
			
			// subtract 2 from each chunk pos so the target chunk is near the center
			DhChunkPos genMinChunkPos = new DhChunkPos(
				centerChunkPos.getX() - 1,
				centerChunkPos.getZ() - 1);
			
			ChunkGenEvent genEvent = new ChunkGenEvent(
				genMinChunkPos,
				// 4 chunks wide mean we get 1 to 2 chunks of buffer around the target position
				// hopefully this is enough to get a decent example of what the target chunk looks like
				4,
				this.genParams.dhChunkGenerator,
				EDhApiDistantGeneratorMode.SURFACE, EDhApiWorldGenerationStep.SURFACE,
				/*loadChunksFromDisk*/ false,
				(IChunkWrapper chunkWrapper) ->
				{
					for (int relX = 0; relX < LodUtil.CHUNK_WIDTH; relX++)
					{
						for (int relZ = 0; relZ < LodUtil.CHUNK_WIDTH; relZ++)
						{
							int height = chunkWrapper.getSolidHeightMapValue(relX, relZ);
							
							IBiomeWrapper biome = chunkWrapper.getBiome(relX, height, relZ);
							IBlockStateWrapper block = chunkWrapper.getBlockState(relX, height, relZ);
							
							HashMap<IBlockStateWrapper, Integer> blockCounts = biomeBlockCounts.computeIfAbsent(biome, b -> new HashMap<>());
							blockCounts.merge(block, 1, Integer::sum);
							
							// fallback in the off chance that every biome the chunk generates is invalid
							if (fallbackBlockRef.get() == null
								&& chunkWrapper.getChunkPos().equals(centerChunkPos)
								&& chunkWrapper.getChunkPos().contains(centerBlockPos))
							{
								fallbackBlockRef.set(block);
							}
						}
					}
				});
			this.genParams.dhChunkGenerator.generateChunks(genEvent);
		}
		
		//endregion
		
		
		
		//===================//
		// process generated //
		// biome/block pairs //
		//===================//
		//region
		
		for (IBiomeWrapper biome : biomeBlockCounts.keySet())
		{
			BlockCountPair newPair = getMostCommonBlockForBiomeFromMap(biomeBlockCounts, biome);
			if (newPair == null)
			{
				continue;
			}
			
			// require a moderate number of surface blocks be found
			// to prevent tiny biomes skewing the data
			if (newPair.count < 32)
			{
				continue;
			}
			
			
			// add this biome/block
			if (!this.biomeToBlockWrapper.containsKey(biome))
			{
				this.biomeToBlockWrapper.put(biome, newPair);
			}
			else
			{
				// replace the pair if it has a higher count than the previous best
				this.biomeToBlockWrapper.compute(biome, (IBiomeWrapper existingBiome, BlockCountPair existingPair) ->
				{
					if (existingPair == null
						|| existingPair.count < newPair.count)
					{
						return newPair;
					}
					
					return existingPair;
				});
			}
		}
		
		existingBlockCountPair = this.biomeToBlockWrapper.get(desiredBiomeWrapper);
		if (existingBlockCountPair != null)
		{
			return existingBlockCountPair.blockStateWrapper;
		}
		
		//endregion
		
		
		
		BlockCountPair pair = getMostCommonBlockForBiomeFromMap(biomeBlockCounts, desiredBiomeWrapper);
		if (pair != null)
		{
			// if we didn't find enough blocks to normally consider this
			// biome as "found"
			// use whatever we did find as a base
			this.biomeToBlockWrapper.putIfAbsent(desiredBiomeWrapper, pair);
		}
		
		BlockCountPair foundBlockPair = this.biomeToBlockWrapper.get(desiredBiomeWrapper);
		if (foundBlockPair != null)
		{
			return foundBlockPair.blockStateWrapper;
		}
		
		// if nothing was found that likely means the biomes in the chunk are corrupted
		// and/or invalid, just return the block in the exact center of
		// the generated area
		if (fallbackBlockRef.get() != null)
		{
			pair = new BlockCountPair(fallbackBlockRef.get(), 1);
			this.biomeToBlockWrapper.putIfAbsent(desiredBiomeWrapper, pair);
			return pair.blockStateWrapper;
		}
		
		
		// if no blocks were found for this biome at all
		// (first off: how?)
		// use dirt as a sane base
		{
			BlockStateWrapper dirtBlock = BlockStateWrapper.getDirtBlockStateWrapper(this.serverLevelWrapper);
			pair = new BlockCountPair(dirtBlock, 0);
			this.biomeToBlockWrapper.putIfAbsent(desiredBiomeWrapper, pair);
			return pair.blockStateWrapper;
		}
	}
	
	@Nullable
	private static BlockCountPair getMostCommonBlockForBiomeFromMap(
		HashMap<IBiomeWrapper, HashMap<IBlockStateWrapper, Integer>> biomeBlockCounts, IBiomeWrapper biome)
	{
		HashMap<IBlockStateWrapper, Integer> blockCounts = biomeBlockCounts.get(biome);
		if (blockCounts == null || blockCounts.isEmpty())
		{
			return null;
		}
		
		IBlockStateWrapper mostCommonBlock = null;
		int highestCount = -1;
		
		for (HashMap.Entry<IBlockStateWrapper, Integer> entry : blockCounts.entrySet())
		{
			if (entry.getValue() > highestCount)
			{
				highestCount = entry.getValue();
				mostCommonBlock = entry.getKey();
			}
		}
		
		return new BlockCountPair(mostCommonBlock, highestCount);
	}
	
	//endregion
	
	
	
	//=============//
	// biome logic //
	//=============//
	//region
	
	/** 
	 * The returned object may contain caches that aren't thread safe,
	 * so it should only be used by the thread that created it.
	 */
	private static IBiomeGetter createBiomeGetter(GenParams genParams)
	{
		#if MC_VER <= MC_26_2_0
		return (quartX, quartY, quartZ) -> 
			genParams.biomeSource.getNoiseBiome(
				quartX, quartY, quartZ, 
				genParams.randomState.sampler()
			);
		#else
		return (quartX, quartY, quartZ) ->
		{
			return genParams.biomeSource
				.createCachingResolver(genParams.randomState)
				.getNoiseBiome(quartX, quartY, quartZ);
		};
		#endif
	}
	
	private static Holder<Biome> getBiomeAtBlockPos(
		IBiomeGetter biomeGetter,
		int blockX, int blockY, int blockZ)
	{
		return biomeGetter.getNoiseBiome(
			QuartPos.fromBlock(blockX),
			QuartPos.fromBlock(blockY),
			QuartPos.fromBlock(blockZ));
	}
	
	#if MC_VER > MC_26_2_0
	/** 
	 * Unlike {@link IBiomeWrapper#isColdBiome()} this handles temperature changes 
	 * due to height, so tall mountains will have snow on their peaks.
	 */
	private boolean isColumnFrozen(
		Holder<Biome> biomeHolder, IBlockStateWrapper surfaceBlock,
		int blockX, int blockZ,
		int relativeSurfaceHeight, int relativeWaterHeight)
	{
		Biome biome = biomeHolder.value();
		int seaLevel = this.genParams.chunkGenerator.getSeaLevel();
		int levelMinHeight = this.serverLevelWrapper.getMinHeight();
		
		if (relativeWaterHeight != NO_WATER_HEIGHT)
		{
			// ice replaces the top water block
			BlockPos waterPos = new BlockPos(blockX, relativeWaterHeight + levelMinHeight - 1, blockZ);
			return !biome.warmEnoughToRain(waterPos, seaLevel);
		}
		
		// snow is placed on top of the surface
		BlockPos snowPos = new BlockPos(blockX, relativeSurfaceHeight + levelMinHeight, blockZ);
		return biome.getPrecipitationAt(snowPos, seaLevel) == Biome.Precipitation.SNOW
			// snow can't be placed on some blocks (IE packed ice)
			&& !((BlockStateWrapper) surfaceBlock).blockState.is(BlockTags.CANNOT_SUPPORT_SNOW_LAYER);
	}
	#endif
	
	//endregion
	
	
	
	//=====================//
	// noise surface logic //
	//=====================//
	//region
	
	private static int findSurfaceHeight(GenParams genParams, ILevelWrapper levelWrapper, int blockX, int blockZ)
	{
		// super flat generates differently and
		// must be handled separately
		if (genParams.isSuperFlatWorld)
		{
			return findSuperFlatHeight(genParams, blockX, blockZ);
		}
		
		
		#if MC_VER > MC_26_2_0
		return genParams.heightFinder.findSurfaceHeight(blockX, blockZ);
		#else
		
		// stat notes:
		// each are with 24 cores for DH
		// 128 render distance
		// terralith world
		// MC 26.2
		
		
		// 15.9 million // 37 sec
		// this is the most accurate but also the slowest (especially for extended height worlds)
		return findSurfaceHeightMarching(genParams, levelWrapper, blockX, blockZ);
		
		
		//// 3.3 million // 23 sec
		//// this is the fastest but most likely to have incorrect height if overhangs exist
		//return binarySearchSurfaceHeight(levelWrapper, blockX, blockZ);
		
		
		//// 5.3 million // 27 sec
		//// middle ground between binary search for best-case scenarios
		//// and marching for accuracy
		//// can have issues with large caverns
		//int candidate = binarySearchSurfaceHeight(levelWrapper, blockX, blockZ);
		//
		//if (sanityCheckSurface(levelWrapper, blockX, blockZ, candidate))
		//{
		//	return candidate;
		//}
		//
		//// fall back to the slower, anomaly-aware marching approach
		//return findSurfaceHeightMarching(genParams, levelWrapper, blockX, blockZ);
		#endif
	}
	
	private static int findSuperFlatHeight(GenParams genParams, int blockX, int blockZ)
	{
		// if a height hasn't been found yet,
		// calculate it from a couple of actually generated chunks
		if (genParams.superFlatHeight == Integer.MIN_VALUE)
		{
			// this will fire on multiple threads the first time,
			// but that isn't a big deal
			
			AtomicInteger heightSumRef = new AtomicInteger(0);
			AtomicInteger heightCountRef = new AtomicInteger(0);
			
			// center pos shouldn't matter, but we'll do one at the requested position just in case
			DhChunkPos chunkPos = new DhChunkPos(new DhBlockPos2D(blockX, blockZ));
			ChunkGenEvent genEvent = new ChunkGenEvent(
				chunkPos,
				2,
				genParams.dhChunkGenerator,
				EDhApiDistantGeneratorMode.SURFACE, EDhApiWorldGenerationStep.SURFACE,
				/*loadChunksFromDisk*/ false,
				(IChunkWrapper chunkWrapper) ->
				{
					for (int x = 0; x < LodUtil.CHUNK_WIDTH; x++)
					{
						for (int z = 0; z < LodUtil.CHUNK_WIDTH; z++)
						{
							int height = chunkWrapper.getSolidHeightMapValue(x, z);
							heightSumRef.addAndGet(height);
							heightCountRef.incrementAndGet();
						}
					}
				});
			genParams.dhChunkGenerator.generateChunks(genEvent);
			
			int averageHeight = heightSumRef.get() / heightCountRef.get();
			genParams.superFlatHeight = averageHeight;
		}
		
		// using a cached value makes world gen very fast
		return genParams.superFlatHeight;
	}
	
	#if MC_VER <= MC_26_2_0
	
	/** 
	 * May behave strangely if the world has very large overhangs. <br>
	 * But most don't so this is a very fast way to find the surface height.
	 */
	private static int binarySearchSurfaceHeight(
		GenParams genParams,
		ILevelWrapper levelWrapper,
		int blockX, int blockZ)
	{
		int nonSolidY = levelWrapper.getMaxHeight();
		int solidY = levelWrapper.getMinHeight() - 1;
		
		
		// just in case the max height is solid
		if (isNoiseSolidAtBlockPos(genParams, blockX, nonSolidY, blockZ))
		{
			return nonSolidY + 1;
		}
		
		
		// binary search
		while (nonSolidY - solidY > 1)
		{
			int mid = (int)((nonSolidY / 2.0) + (solidY / 2.0));
			if (isNoiseSolidAtBlockPos(genParams, blockX, mid, blockZ))
			{
				solidY = mid;
			}
			else
			{
				nonSolidY = mid;
			}
		}
		
		return solidY + 1;
	}
	
	
	private static int findSurfaceHeightMarching(
		GenParams genParams,
		ILevelWrapper levelWrapper,
		int blockX, int blockZ)
	{
		int top = levelWrapper.getMaxHeight();
		int bottom = levelWrapper.getMinHeight();
		int prevY = top;
		int y = (top - MARCH_STEP);
		
		while (y >= bottom)
		{
			if (isNoiseSolidAtBlockPos(genParams, blockX, y, blockZ))
			{
				return binaryFindSurfaceHeight(
					genParams,
					blockX, blockZ, 
					prevY, y) + 1;
			}
			else
			{
				prevY = y;
				y -= MARCH_STEP;
			}
		}
		
		// should only happen on empty worlds (ie the end)
		return levelWrapper.getMinHeight();
	}
	
	private static int binaryFindSurfaceHeight(
		GenParams genParams, 
		int blockX, int blockZ, 
		int highNonSolidY, int lowSolidY)
	{
		while (highNonSolidY - lowSolidY > 1)
		{
			int mid = (int)((highNonSolidY / 2.0) + (lowSolidY / 2.0));
			if (isNoiseSolidAtBlockPos(genParams, blockX, mid, blockZ))
			{
				lowSolidY = mid;
			}
			else
			{
				highNonSolidY = mid;
			}
		}
		
		return lowSolidY;
	}
	
	
	/**
	 * Checks a few positions around the given height
	 * to confirm it is the highest solid point. <Br><Br>
	 * 
	 * This is helpful for validating worlds with overhangs that would cause
	 * the binary search to find the wrong solid point.
	 */
	private static boolean sanityCheckSurface(
		GenParams genParams, ILevelWrapper levelWrapper,
		int blockX, int blockZ, int candidateSurfaceY)
	{
		int solidTopY = candidateSurfaceY - 1;
		
		// look below the point
		int levelMinY = levelWrapper.getMinHeight();
		for (int depth : SANITY_CHECK_DEPTHS)
		{
			int checkY = solidTopY - depth;
			if (checkY < levelMinY)
			{
				// no need to check below the world
				break;
			}
			
			if (!isNoiseSolidAtBlockPos(genParams, blockX, checkY, blockZ))
			{
				// there is empty space below us
				return false;
			}
		}
		
		
		// look above the point
		int levelMaxY = levelWrapper.getMaxHeight();
		for (int height : SANITY_CHECK_HEIGHTS)
		{
			int checkY = solidTopY + height;
			if (checkY >= levelMaxY)
			{
				// no need to check above the world
				break;
			}
			
			if (isNoiseSolidAtBlockPos(genParams, blockX, checkY, blockZ))
			{
				// there is something solid above us
				return false;
			}
		}
		
		return true;
	}
	
	
	private static boolean isNoiseSolidAtBlockPos(GenParams genParams, int blockX, int blockY, int blockZ)
	{ return genParams.cachedDensity.sampleValue(blockX, blockY, blockZ) > 0.0; }
	
	#endif
	
	//endregion
	
	
	
	//================//
	// base overrides //
	//================//
	//region
	
	@Override 
	public void close()
	{
		// nothing currently needed
	}
	
	//endregion
	
	
	
	//================//
	// helper classes //
	//================//
	//region
	
	private static class GenParams
	{
		/** needed to generate chunks surfaces to determine biome block mappings */
		@WillNotClose
		public final DhChunkGenerator dhChunkGenerator;
		
		public ServerLevel serverLevel;
		public RandomState randomState;
		public ChunkGenerator chunkGenerator;
		public BiomeSource biomeSource;
		
		public int relativeSeaLevel;
		public int relativeMaxHeight;
		
		#if MC_VER <= MC_26_2_0
		public DensityFunction density;
		private final RoughSurfaceDensitySampler cachedDensity;
		#else
		private final RoughSurfaceHeightFinder heightFinder;
		/** null if this world doesn't use MC's surface rules */
		@Nullable
		private volatile RoughSurfaceBlockFinder surfaceBlockFinder = null;
		/** null if this world doesn't have structures */
		@Nullable
		private RoughStructureGenerator structureGenerator = null;
		/** null if this world doesn't have trees */
		@Nullable
		private RoughTreeGenerator treeGenerator = null;
		#endif
		
		public boolean isSuperFlatWorld;
		public int superFlatHeight = Integer.MIN_VALUE;
		
		
		
		public GenParams(DhChunkGenerator dhChunkGenerator, IServerLevelWrapper serverLevelWrapper)
		{
			this.dhChunkGenerator = dhChunkGenerator;
			
			this.serverLevel = ((ServerLevelWrapper)serverLevelWrapper).getWrappedMcObject();
			this.randomState = this.serverLevel.getChunkSource().randomState();
			this.chunkGenerator = this.serverLevel.getChunkSource().getGenerator();
			this.biomeSource = this.chunkGenerator.getBiomeSource();
			
			// ServerLevel has an incorrect seaLevel getter for MC 1.21.1, so we need to get it from the
			// chunk generator
			this.relativeSeaLevel = this.chunkGenerator.getSeaLevel() - serverLevelWrapper.getMinHeight();
			this.relativeMaxHeight = serverLevelWrapper.getMaxHeight() - serverLevelWrapper.getMinHeight();
			
			
			// superflat worlds don't have the noise functions we normally use
			this.isSuperFlatWorld = this.chunkGenerator
				.getClass()
				.equals(FlatLevelSource.class);
			
			// the nether can't have a surface generated 
			if (serverLevelWrapper.hasCeiling())
			{
				this.isSuperFlatWorld = true;
			}
			
			
			
			// density setup //
			//region
			
			#if MC_VER <= MC_26_2_0
			
			this.density = this.randomState.router().finalDensity();
			this.cachedDensity = new RoughSurfaceDensitySampler(this.density);
			
			#else
			
			this.heightFinder = new RoughSurfaceHeightFinder(
				this.randomState, 
				serverLevelWrapper.getMinHeight(), serverLevelWrapper.getMaxHeight());
			
			if (!this.isSuperFlatWorld
				&& this.chunkGenerator instanceof NoiseBasedChunkGenerator noiseGenerator)
			{
				this.surfaceBlockFinder = new RoughSurfaceBlockFinder(this.randomState, noiseGenerator, this.serverLevel);
				
				try
				{
					this.treeGenerator = new RoughTreeGenerator(this.serverLevel, this.chunkGenerator);
				}
				catch (Exception e)
				{
					LOGGER.warn("Unable to set up rough tree generation, trees will be missing from distant LODs until their chunks are generated. Error: [" + e.getMessage() + "].", e);
				}
				
				if (this.serverLevel.structureManager().shouldGenerateStructures())
				{
					this.structureGenerator = new RoughStructureGenerator(
						this.serverLevel, this.chunkGenerator,
						this.serverLevel.getChunkSource().getGeneratorState(), this.serverLevel.getStructureTemplateManager(),
						this.heightFinder::findSurfaceHeight);
				}
			}
			
			#endif
			//endregion
			
		}
		
		public void createThreadLocals()
		{
			#if MC_VER <= MC_26_2_0
			this.cachedDensity.createThreadLocal();
			#else
			this.heightFinder.createThreadLocal();
			#endif
		}
		
		public void removeThreadLocals()
		{
			#if MC_VER <= MC_26_2_0
			this.cachedDensity.removeThreadLocal();
			#else
			this.heightFinder.removeThreadLocal();
			#endif
		}
	}
	
	/** wraps MC's biome lookup, whose class name and parameters change between MC versions */
	@FunctionalInterface
	private interface IBiomeGetter
	{
		/** positions are in quarts, IE block position / 4 */
		Holder<Biome> getNoiseBiome(int quartX, int quartY, int quartZ);
	}
	
	private static class BlockCountPair
	{
		public final IBlockStateWrapper blockStateWrapper;
		public final int count;
		
		public BlockCountPair(IBlockStateWrapper blockStateWrapper, int count)
		{
			this.blockStateWrapper = blockStateWrapper;
			this.count = count;
		}
		
		@Override
		public String toString()
		{
			// count first for easier reading with long block serials
			return this.count + " - " + this.blockStateWrapper.getSerialString();
		}
		
	}
	
	//endregion
	
	
	
}

#endif