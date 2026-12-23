package com.seibel.distanthorizons.common.wrappers.worldGeneration.roughSurface;

#if MC_VER <= MC_26_2_0

/** this only works for MC 26.3 and newer */
public class DhRoughHeightGrid { }

#else

import com.seibel.distanthorizons.common.wrappers.worldGeneration.mimicObject.RoughWorldGenLevel;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.world.level.ChunkPos;

/** 
 * Finds the terrain height every few blocks and interpolates the rest,
 * since structures need the height for thousands of columns. <br>
 * Not thread safe.
 */
public final class DhRoughHeightGrid implements RoughWorldGenLevel.IHeightGetter
{
	/** MC's terrain noise is also interpolated every 4 blocks, so this doesn't lose much detail */
	private static final int SPACING = 4;
	private static final int HEIGHT_NOT_FOUND = Integer.MIN_VALUE;
	
	private final RoughWorldGenLevel.IHeightGetter parent;
	private final int levelMinHeight;
	private final Long2IntOpenHashMap heightByPos = new Long2IntOpenHashMap();
	
	
	
	public DhRoughHeightGrid(RoughWorldGenLevel.IHeightGetter parent, int levelMinHeight)
	{
		this.parent = parent;
		this.levelMinHeight = levelMinHeight;
		this.heightByPos.defaultReturnValue(HEIGHT_NOT_FOUND);
	}
	
	
	
	@Override
	public int getHeight(int blockX, int blockZ)
	{
		int gridX = Math.floorDiv(blockX, SPACING) * SPACING;
		int gridZ = Math.floorDiv(blockZ, SPACING) * SPACING;
		if (gridX == blockX && gridZ == blockZ)
		{
			return this.getGridHeight(gridX, gridZ);
		}
		
		int h00 = this.getGridHeight(gridX, gridZ);
		int h10 = this.getGridHeight(gridX + SPACING, gridZ);
		int h01 = this.getGridHeight(gridX, gridZ + SPACING);
		int h11 = this.getGridHeight(gridX + SPACING, gridZ + SPACING);
		
		double percentX = (blockX - gridX) / (double) SPACING;
		double percentZ = (blockZ - gridZ) / (double) SPACING;
		
		if (h00 <= this.levelMinHeight || h10 <= this.levelMinHeight 
			|| h01 <= this.levelMinHeight || h11 <= this.levelMinHeight)
		{
			// don't create a slope between floating islands and the void
			return (percentX < 0.5)
				? ((percentZ < 0.5) ? h00 : h01)
				: ((percentZ < 0.5) ? h10 : h11);
		}
		
		double north = h00 + (h10 - h00) * percentX;
		double south = h01 + (h11 - h01) * percentX;
		return (int) Math.round(north + (south - north) * percentZ);
	}
	private int getGridHeight(int gridX, int gridZ)
	{
		long key = ChunkPos.pack(gridX, gridZ);
		int height = this.heightByPos.get(key);
		if (height == HEIGHT_NOT_FOUND)
		{
			height = this.parent.getHeight(gridX, gridZ);
			this.heightByPos.put(key, height);
		}
		return height;
	}
}
#endif
