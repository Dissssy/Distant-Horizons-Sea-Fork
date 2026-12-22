package com.seibel.distanthorizons.common.wrappers.worldGeneration;

#if MC_VER <= MC_26_2_0

/** 
 * this only works for MC 26.3 and newer
 * since it relies on MC's reworked density functions. 
 */
public class RoughSurfaceHeightFinder { }

#else

import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.core.logging.DhLogger;
import com.seibel.distanthorizons.core.logging.DhLoggerBuilder;

import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunctions;

import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * Quickly finds the terrain height for individual block columns. <br><br>
 *
 * If possible this uses the density MC calculates before carving out caves (named "sloped_cheese").
 * That density is much faster to sample and, since cave openings aren't included,
 * doesn't create random holes in the surface.
 * If that isn't available the world's final density is used instead.
 */
public final class RoughSurfaceHeightFinder
{
	public static final DhLogger LOGGER = new DhLoggerBuilder()
		.name("LOD World Gen - Rough Surface Height")
		.fileLevelConfig(Config.Common.Logging.logWorldGenEventToFile)
		.build();
	
	/** the end of the registry path MC uses for terrain density before caves are added */
	private static final String CAVELESS_DENSITY_PATH_SUFFIX = "/sloped_cheese";
	
	/** 
	 * Measured in blocks. 
	 * Matches the height of MC's overworld noise cells. 
	 */
	private static final int MIN_STEP = 8;
	/** measured in blocks */
	private static final int SMALL_CELL_HEIGHT = 4;
	/** measured in blocks */
	private static final int MAX_STEP = 64;
	/**
	 * Caveless density decreases roughly linearly the farther up a position is from the ground,
	 * so we can take larger steps when the density is low. <br>
	 * Smaller numbers are faster but may skip over thin overhangs and peaks.
	 */
	private static final float DENSITY_PER_STEP = 0.5f;
	
	// validation compares a (width * width) grid of columns
	private static final int VALIDATION_WIDTH = 8;
	private static final int VALIDATION_BLOCK_SPACING = 1024;
	/** 
	 * measured in blocks, some deviation is expected since cave openings
	 * are only present in the final density
	 */
	private static final int VALIDATION_MAX_HEIGHT_DEVIATION = 8;
	/** vanilla worlds are generally below 0.05 */
	private static final double VALIDATION_MAX_DEVIATING_PERCENT = 0.2;
	
	
	
	private final int minHeightInclusive;
	/** the highest position that will be sampled */
	private final int topSampleY;
	
	private final RoughSurfaceDensitySampler densitySampler;
	/** if false {@link RoughSurfaceHeightFinder#densitySampler} is using the world's final density */
	public final boolean usingCavelessDensity;
	
	
	
	//=============//
	// constructor //
	//=============//
	//region
	
	public RoughSurfaceHeightFinder(RandomState randomState, int minHeightInclusive, int maxHeightExclusive)
	{
		this.minHeightInclusive = minHeightInclusive;
		// keep samples aligned to MC's noise cells
		this.topSampleY = Math.max(minHeightInclusive, Math.floorDiv(maxHeightExclusive, MIN_STEP) * MIN_STEP - MIN_STEP);
		
		DensityFunction finalDensity = randomState.router.finalDensity();
		RoughSurfaceDensitySampler finalSampler = new RoughSurfaceDensitySampler(randomState, finalDensity);
		RoughSurfaceDensitySampler cavelessSampler = this.tryCreateCavelessSampler(randomState, finalDensity, finalSampler);
		
		this.usingCavelessDensity = (cavelessSampler != null);
		this.densitySampler = this.usingCavelessDensity ? cavelessSampler : finalSampler;
	}
	
	/** @return null if the world doesn't have a usable caveless density */
	@Nullable
	private RoughSurfaceDensitySampler tryCreateCavelessSampler(
		RandomState randomState, DensityFunction finalDensity, 
		RoughSurfaceDensitySampler finalSampler)
	{
		try
		{
			DensityFunction cavelessDensity = findCavelessDensity(finalDensity);
			if (cavelessDensity == null)
			{
				LOGGER.debug("No caveless density found, using final density.");
				return null;
			}
			
			RoughSurfaceDensitySampler cavelessSampler = new RoughSurfaceDensitySampler(randomState, cavelessDensity);
			if (!this.cavelessMatchesFinalDensity(cavelessSampler, finalSampler))
			{
				LOGGER.info("Caveless density doesn't match the world's terrain, using slower final density.");
				return null;
			}
			
			return cavelessSampler;
		}
		catch (Exception e)
		{
			LOGGER.warn("Unable to use caveless density, using slower final density. Error: [" + e.getMessage() + "].", e);
			return null;
		}
	}
	
	/** 
	 * Only returns a density if it's used by the given final density,
	 * that way we don't use a different dimension's terrain.
	 */
	@Nullable
	private static DensityFunction findCavelessDensity(DensityFunction finalDensity)
	{
		Set<DensityFunction> visited = Collections.newSetFromMap(new IdentityHashMap<>());
		DensityFunction[] foundRef = new DensityFunction[1];
		visitDensity(finalDensity, visited, foundRef);
		return foundRef[0];
	}
	private static DensityFunction visitDensity(DensityFunction input, Set<DensityFunction> visited, DensityFunction[] foundRef)
	{
		if (foundRef[0] != null)
		{
			return input;
		}
		
		DensityFunction densityFunction = input;
		if (input instanceof DensityFunctions.HolderHolder holder)
		{
			densityFunction = holder.function().value();
			
			boolean isCaveless = holder.function().unwrapKey()
				.map((key) -> key.identifier().getPath().endsWith(CAVELESS_DENSITY_PATH_SUFFIX))
				.orElse(false);
			if (isCaveless)
			{
				foundRef[0] = densityFunction;
				return input;
			}
		}
		
		if (visited.add(densityFunction))
		{
			// nothing is actually re-written, this is just the only way to access a function's children
			densityFunction.rewriteChildren((child) -> visitDensity(child, visited, foundRef));
		}
		return input;
	}
	
	/** 
	 * Datapacks and other dimensions can heavily modify the caveless density before using it
	 * (IE The End uses it to separate the islands), in which case it can't be used on its own.
	 */
	private boolean cavelessMatchesFinalDensity(RoughSurfaceDensitySampler cavelessSampler, RoughSurfaceDensitySampler finalSampler)
	{
		int comparedCount = 0;
		int deviatingCount = 0;
		
		cavelessSampler.createThreadLocal();
		finalSampler.createThreadLocal();
		try
		{
			for (int x = 0; x < VALIDATION_WIDTH; x++)
			{
				for (int z = 0; z < VALIDATION_WIDTH; z++)
				{
					int blockX = (x - (VALIDATION_WIDTH / 2)) * VALIDATION_BLOCK_SPACING;
					int blockZ = (z - (VALIDATION_WIDTH / 2)) * VALIDATION_BLOCK_SPACING;
					
					int cavelessHeight = this.findSurfaceHeight(cavelessSampler, true, blockX, blockZ);
					int finalHeight = this.findSurfaceHeight(finalSampler, false, blockX, blockZ);
					if (cavelessHeight == this.minHeightInclusive 
						&& finalHeight == this.minHeightInclusive)
					{
						// empty columns don't tell us anything
						continue;
					}
					
					comparedCount++;
					if (Math.abs(cavelessHeight - finalHeight) > VALIDATION_MAX_HEIGHT_DEVIATION)
					{
						deviatingCount++;
					}
				}
			}
		}
		finally
		{
			cavelessSampler.removeThreadLocal();
			finalSampler.removeThreadLocal();
		}
		
		LOGGER.debug("Caveless density deviated in [" + deviatingCount + "] of [" + comparedCount + "] columns.");
		return comparedCount != 0
			&& deviatingCount <= (comparedCount * VALIDATION_MAX_DEVIATING_PERCENT);
	}
	
	//endregion
	
	
	
	//==============//
	// thread local //
	//==============//
	//region
	
	/** must be called before {@link RoughSurfaceHeightFinder#findSurfaceHeight(int, int)} */
	public void createThreadLocal() { this.densitySampler.createThreadLocal(); }
	public void removeThreadLocal() { this.densitySampler.removeThreadLocal(); }
	
	//endregion
	
	
	
	//================//
	// height finding //
	//================//
	//region
	
	/** 
	 * @return the block position directly above the highest solid block,
	 *         or the level's min height if the column is empty
	 */
	public int findSurfaceHeight(int blockX, int blockZ)
	{ return this.findSurfaceHeight(this.densitySampler, this.usingCavelessDensity, blockX, blockZ); }
	
	private int findSurfaceHeight(
		RoughSurfaceDensitySampler sampler, boolean isCavelessDensity, 
		int blockX, int blockZ)
	{
		int airY = this.topSampleY;
		float airDensity = sampler.sampleValue(blockX, airY, blockZ);
		if (airDensity > 0)
		{
			return airY + MIN_STEP;
		}
		
		
		// march down until we hit something solid
		while (airY > this.minHeightInclusive)
		{
			int step = isCavelessDensity ? getStep(airDensity) : MIN_STEP;
			int y = Math.max(this.minHeightInclusive, airY - step);
			float density = sampler.sampleValue(blockX, y, blockZ);
			if (density <= 0)
			{
				airY = y;
				airDensity = density;
				continue;
			}
			
			
			// if we took a large step, march back up to find the surface
			while (y + MIN_STEP < airY)
			{
				int aboveY = y + MIN_STEP;
				float aboveDensity = sampler.sampleValue(blockX, aboveY, blockZ);
				if (aboveDensity <= 0)
				{
					airY = aboveY;
					airDensity = aboveDensity;
					break;
				}
				
				y = aboveY;
				density = aboveDensity;
			}
			
			// some dimensions (IE The End) have noise cells that are half as tall
			if (!isCavelessDensity
				&& airY - y > SMALL_CELL_HEIGHT)
			{
				int middleY = y + SMALL_CELL_HEIGHT;
				float middleDensity = sampler.sampleValue(blockX, middleY, blockZ);
				if (middleDensity > 0)
				{
					y = middleY;
					density = middleDensity;
				}
				else
				{
					airY = middleY;
					airDensity = middleDensity;
				}
			}
			
			// MC interpolates density between noise cells,
			// so we can estimate where the surface is without any additional samples
			int cellHeight = airY - y;
			int solidBlockCount = (int) Math.ceil(cellHeight * (density / (density - airDensity)));
			return y + Math.min(solidBlockCount, cellHeight);
		}
		
		return this.minHeightInclusive;
	}
	
	/** @param airDensity should be zero or negative */
	private static int getStep(float airDensity)
	{
		int stepCount = 1 + (int) Math.min(-airDensity / DENSITY_PER_STEP, MAX_STEP);
		return Math.min(stepCount * MIN_STEP, MAX_STEP);
	}
	
	//endregion
	
	
	
}
#endif
