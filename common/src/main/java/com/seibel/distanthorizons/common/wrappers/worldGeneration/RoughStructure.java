package com.seibel.distanthorizons.common.wrappers.worldGeneration;

#if MC_VER <= MC_26_2_0

/** this only works for MC 26.3 and newer */
public class RoughStructure { }

#else

import com.seibel.distanthorizons.common.wrappers.worldGeneration.mimicObject.RoughWorldGenLevel;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * The blocks for a single structure (IE a whole village), stored by column.
 * Immutable once created, so it can be used by multiple threads.
 */
public final class RoughStructure
{
	/** used if a structure couldn't generate, IE it was in the wrong biome */
	public static final RoughStructure EMPTY = new RoughStructure(null, new ArrayList<>());
	
	/** how far outside a building the terrain is blended, measured in blocks */
	public static final int TERRAIN_BLEND_RADIUS = 8;
	/** 
	 * Structure blocks deeper than this aren't visible so they aren't stored. 
	 * Slightly below the surface is kept to handle small differences in LOD height.
	 */
	private static final int MAX_BLOCKS_BELOW_SURFACE = 4;
	
	
	/** null if empty */
	@Nullable
	private final BoundingBox boundingBox;
	/** buildings that need flat ground */
	private final List<FlatArea> flatAreas;
	private final Long2ObjectOpenHashMap<Column> columnByPos = new Long2ObjectOpenHashMap<>();
	private int blockCount = 0;
	
	
	
	//=============//
	// constructor //
	//=============//
	//region
	
	private RoughStructure(@Nullable BoundingBox boundingBox, List<FlatArea> flatAreas)
	{
		this.boundingBox = boundingBox;
		this.flatAreas = flatAreas;
	}
	
	/** @param boundingBox must contain every block the structure can place */
	public static RoughStructure createWithoutBlocks(StructureStart start, BoundingBox boundingBox)
	{
		ArrayList<FlatArea> flatAreas = new ArrayList<>();
		
		// other adjustments are only used underground
		TerrainAdjustment terrainAdjustment = start.getStructure().terrainAdaptation();
		if (terrainAdjustment == TerrainAdjustment.BEARD_THIN
			|| terrainAdjustment == TerrainAdjustment.BEARD_BOX)
		{
			for (StructurePiece piece : start.getPieces())
			{
				BoundingBox pieceBox = piece.getBoundingBox();
				if (!(piece instanceof PoolElementStructurePiece poolPiece))
				{
					flatAreas.add(new FlatArea(pieceBox, pieceBox.minY()));
				}
				else if (poolPiece.getElement().getProjection() == StructureTemplatePool.Projection.RIGID)
				{
					flatAreas.add(new FlatArea(pieceBox, pieceBox.minY() + poolPiece.getGroundLevelDelta()));
				}
				// paths follow the terrain, so they don't change it 
			}
		}
		
		return new RoughStructure(boundingBox, flatAreas);
	}
	
	/** should only be called once, before other threads can see this object */
	public void setBlocks(RoughWorldGenLevel level)
	{
		// group by column
		Long2ObjectOpenHashMap<LongArrayList> positionsByColumn = new Long2ObjectOpenHashMap<>();
		for (Long2ObjectMap.Entry<BlockState> entry : level.getPlacedBlocks().long2ObjectEntrySet())
		{
			long blockPos = entry.getLongKey();
			int blockX = BlockPos.getX(blockPos);
			int blockY = BlockPos.getY(blockPos);
			int blockZ = BlockPos.getZ(blockPos);
			
			int terrainHeight = level.getTerrainHeight(blockX, blockZ);
			if (blockY < terrainHeight - MAX_BLOCKS_BELOW_SURFACE)
			{
				continue;
			}
			if (blockY >= terrainHeight
				&& blockY >= level.getSeaLevel()
				&& entry.getValue().isAir())
			{
				// already air
				continue;
			}
			
			positionsByColumn
				.computeIfAbsent(ChunkPos.pack(blockX, blockZ), (key) -> new LongArrayList())
				.add(blockPos);
		}
		
		// sort and compress
		for (Long2ObjectMap.Entry<LongArrayList> entry : positionsByColumn.long2ObjectEntrySet())
		{
			LongArrayList positions = entry.getValue();
			positions.sort((a, b) -> Integer.compare(BlockPos.getY(a), BlockPos.getY(b)));
			
			int[] heights = new int[positions.size()];
			BlockState[] blockStates = new BlockState[positions.size()];
			for (int i = 0; i < heights.length; i++)
			{
				long blockPos = positions.getLong(i);
				heights[i] = BlockPos.getY(blockPos);
				blockStates[i] = level.getPlacedBlocks().get(blockPos);
			}
			this.columnByPos.put(entry.getLongKey(), new Column(
				level.getTerrainHeight(ChunkPos.getX(entry.getLongKey()), ChunkPos.getZ(entry.getLongKey())),
				heights, blockStates));
			this.blockCount += heights.length;
		}
	}
	
	//endregion
	
	
	
	//=========//
	// getters //
	//=========//
	//region
	
	public boolean isEmpty() { return this.boundingBox == null; }
	public int getBlockCount() { return this.blockCount; }
	
	public boolean intersects(int minBlockX, int minBlockZ, int maxBlockX, int maxBlockZ)
	{
		return this.boundingBox != null
			&& this.boundingBox.intersects(minBlockX, minBlockZ, maxBlockX, maxBlockZ);
	}
	
	/** @return null if this structure doesn't have any blocks in the given column */
	@Nullable
	public Column getColumn(int blockX, int blockZ) { return this.columnByPos.get(ChunkPos.pack(blockX, blockZ)); }
	
	/** 
	 * MC flattens the ground around some structures (IE villages) 
	 * so buildings aren't floating or buried, this is a simplified version of that.
	 * 
	 * @param terrainHeight the original block position directly above the surface
	 * @return the new block position directly above the surface
	 */
	public int getAdjustedTerrainHeight(int blockX, int blockZ, int terrainHeight)
	{
		if (this.flatAreas.isEmpty()
			|| !this.intersects(blockX, blockZ, blockX, blockZ))
		{
			return terrainHeight;
		}
		
		double maxWeight = 0;
		double weightSum = 0;
		double weightedHeightSum = 0;
		for (int i = 0; i < this.flatAreas.size(); i++)
		{
			FlatArea area = this.flatAreas.get(i);
			double weight = area.getWeight(blockX, blockZ);
			if (weight > 0)
			{
				maxWeight = Math.max(maxWeight, weight);
				// prioritize the closest building
				double priority = weight * weight * weight * weight;
				weightSum += priority;
				weightedHeightSum += priority * area.groundHeight;
			}
		}
		
		if (weightSum == 0)
		{
			return terrainHeight;
		}
		
		double flatHeight = weightedHeightSum / weightSum;
		return (int) Math.round(terrainHeight + ((flatHeight - terrainHeight) * maxWeight));
	}
	
	//endregion
	
	
	
	//================//
	// helper classes //
	//================//
	//region
	
	/** A vertical slice of the structure, sorted bottom to top. */
	public static final class Column
	{
		/** 
		 * The block position directly above the surface when this structure was created. 
		 * Should be used instead of the LOD's height, otherwise paths may be buried or floating.
		 */
		public final int terrainHeight;
		/** in block positions, there can be gaps */
		public final int[] heights;
		public final BlockState[] blockStates;
		
		private Column(int terrainHeight, int[] heights, BlockState[] blockStates)
		{
			this.terrainHeight = terrainHeight;
			this.heights = heights;
			this.blockStates = blockStates;
		}
	}
	
	private static final class FlatArea
	{
		private final BoundingBox box;
		/** the block position directly above the ground */
		private final int groundHeight;
		
		private FlatArea(BoundingBox box, int groundHeight)
		{
			this.box = box;
			this.groundHeight = groundHeight;
		}
		
		/** @return 1 inside the area, smoothly going down to 0 */
		private double getWeight(int blockX, int blockZ)
		{
			int distanceX = Math.max(0, Math.max(this.box.minX() - blockX, blockX - this.box.maxX()));
			int distanceZ = Math.max(0, Math.max(this.box.minZ() - blockZ, blockZ - this.box.maxZ()));
			if (distanceX > TERRAIN_BLEND_RADIUS || distanceZ > TERRAIN_BLEND_RADIUS)
			{
				return 0;
			}
			
			double distance = Math.sqrt(distanceX * distanceX + distanceZ * distanceZ);
			double percent = Math.max(0, 1 - (distance / (TERRAIN_BLEND_RADIUS + 1)));
			return percent * percent * (3 - 2 * percent);
		}
	}
	
	//endregion
	
	
	
}
#endif
