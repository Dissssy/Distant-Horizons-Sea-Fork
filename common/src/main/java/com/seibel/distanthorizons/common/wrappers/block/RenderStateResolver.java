/*
 *    This file is part of the Distant Horizons mod
 *    licensed under the GNU LGPL v3 License.
 *
 *    Copyright (C) 2020 James Seibel
 *
 *    This program is free software: you can redistribute it and/or modify
 *    it under the terms of the GNU Lesser General Public License as published by
 *    the Free Software Foundation, version 3.
 *
 *    This program is distributed in the hope that it will be useful,
 *    but WITHOUT ANY WARRANTY; without even the implied warranty of
 *    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *    GNU Lesser General Public License for more details.
 *
 *    You should have received a copy of the GNU Lesser General Public License
 *    along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.seibel.distanthorizons.common.wrappers.block;

#if MC_VER <= MC_1_7_10

import com.seibel.distanthorizons.common.backports.FakeBlockState;
import com.seibel.distanthorizons.common.backports.FakeWorld;
import com.seibel.distanthorizons.common.wrappers.modAccessor.IGtnhLibCommonAccessor;
import com.seibel.distanthorizons.core.dependencyInjection.ModAccessorInjector;
import net.minecraft.block.Block;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.biome.BiomeGenBase;
import org.jetbrains.annotations.Nullable;

/**
 * Reads and places the extra block state ({@link FakeBlockState#extraState}) with GTNHLib. <br>
 * Without GTNHLib no block has one.
 */
public class RenderStateResolver
{
	/** @return true if the block has block properties that aren't derived from its meta (IE fence connections) */
	public static boolean hasNonMetaProperties(Block block, int meta)
	{
		IGtnhLibCommonAccessor gtnhLib = ModAccessorInjector.INSTANCE.get(IGtnhLibCommonAccessor.class);
		return gtnhLib != null && gtnhLib.hasNonMetaBlockProperties(block, meta);
	}
	
	/** 
	 * Like 1.12.2's getActualState every extra state is read when the chunk is read and saved,
	 * so it's exact for everything inside the chunk (IE a double plant's lower half or a flower pot's plant). <br>
	 * Blocks without a tile entity are also resolved again when rendering, with their neighbors from the LOD data.
	 */
	public static boolean isSaved(Block block, int meta)
	{ return hasNonMetaProperties(block, meta); }
	
	/** The LOD data doesn't have tile entities, blocks with one keep their saved extra state. */
	public static boolean needsRenderResolve(Block block, int meta)
	{ return !block.hasTileEntity(meta) && hasNonMetaProperties(block, meta); }
	
	/** @return the block's GTNHLib block state, null without GTNHLib */
	@Nullable
	public static String getBlockStateString(IBlockAccess world, int x, int y, int z)
	{
		IGtnhLibCommonAccessor gtnhLib = ModAccessorInjector.INSTANCE.get(IGtnhLibCommonAccessor.class);
		return (gtnhLib != null) ? gtnhLib.getBlockStateString(world, x, y, z) : null;
	}
	
	/** @return true if the block got GTNHLib properties since the extra state was read */
	public static boolean isOutdated(Block block, int meta, String extraState)
	{
		IGtnhLibCommonAccessor gtnhLib = ModAccessorInjector.INSTANCE.get(IGtnhLibCommonAccessor.class);
		return gtnhLib != null && gtnhLib.isBlockStateOutdated(block, meta, extraState);
	}
	
	/**
	 * The world the block state is shown in. <br>
	 * States with an extra state or block properties that aren't derived from their meta get GTNHLib's fake world
	 * with the block state placed into it (without an extra state the one it has with nothing around it,
	 * IE a lone double plant top gets a lower half),
	 * all others the given fake world, updated for them.
	 */
	public static IBlockAccess getWorld(
		FakeWorld fakeWorld, IBlockAccess realWorld, @Nullable BiomeGenBase biome,
		int x, int y, int z,
		FakeBlockState blockState)
	{
		IGtnhLibCommonAccessor gtnhLib = ModAccessorInjector.INSTANCE.get(IGtnhLibCommonAccessor.class);
		if (gtnhLib != null && (blockState.extraState != null || gtnhLib.hasNonMetaBlockProperties(blockState.block, blockState.meta)))
		{
			return gtnhLib.createBlockStateFakeWorld(x, y, z, blockState.block, blockState.meta, blockState.extraState, biome);
		}
		
		fakeWorld.update(realWorld, biome, x, y, z, blockState);
		return fakeWorld;
	}
	
}

#endif
