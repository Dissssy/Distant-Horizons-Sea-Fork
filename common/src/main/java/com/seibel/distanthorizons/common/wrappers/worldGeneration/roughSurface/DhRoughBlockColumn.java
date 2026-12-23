package com.seibel.distanthorizons.common.wrappers.worldGeneration.roughSurface;

#if MC_VER <= MC_26_2_0

/** this only works for MC 26.3 and newer */
public class DhRoughBlockColumn { }

#else

import com.seibel.distanthorizons.common.wrappers.worldGeneration.mimicObject.RoughWorldGenLevel;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;

/** 
 * A single X/Z position's structure or tree blocks, sorted bottom to top. <br>
 * Doesn't include the terrain.
 */
public final class DhRoughBlockColumn
{
	/** 
	 * Blocks deeper than this aren't visible so they aren't stored. 
	 * Slightly below the surface is kept to handle small differences in LOD height.
	 */
	private static final int MAX_BLOCKS_BELOW_SURFACE = 4;
	
	
	/** 
	 * The block position directly above the surface when these blocks were placed. 
	 * Should be used instead of the LOD's height, otherwise paths may be buried or floating.
	 */
	public final int terrainHeight;
	/** in block positions, there can be gaps */
	public final int[] heights;
	public final BlockState[] blockStates;
	
	
	
	//=============//
	// constructor //
	//=============//
	//region
	
	private DhRoughBlockColumn(int terrainHeight, int[] heights, BlockState[] blockStates)
	{
		this.terrainHeight = terrainHeight;
		this.heights = heights;
		this.blockStates = blockStates;
	}
	
	/** 
	 * Groups every block placed in the given level by its column. 
	 * 
	 * @return keys are from {@link ChunkPos#pack(int, int)} using block positions
	 */
	public static Long2ObjectOpenHashMap<DhRoughBlockColumn> createColumns(RoughWorldGenLevel level)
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
		Long2ObjectOpenHashMap<DhRoughBlockColumn> columnByPos = new Long2ObjectOpenHashMap<>(positionsByColumn.size());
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
			
			int terrainHeight = level.getTerrainHeight(ChunkPos.getX(entry.getLongKey()), ChunkPos.getZ(entry.getLongKey()));
			columnByPos.put(entry.getLongKey(), new DhRoughBlockColumn(terrainHeight, heights, blockStates));
		}
		return columnByPos;
	}
	
	//endregion
	
	
	
}
#endif
