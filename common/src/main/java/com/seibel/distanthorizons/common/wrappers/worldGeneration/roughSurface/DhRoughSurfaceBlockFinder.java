package com.seibel.distanthorizons.common.wrappers.worldGeneration.roughSurface;

#if MC_VER <= MC_26_2_0

/** 
 * this only works for MC 26.3 and newer
 * since it relies on MC's reworked material (surface) rules. 
 */
public class DhRoughSurfaceBlockFinder { }

#else

import net.minecraft.core.Holder;
import net.minecraft.util.context.ContextMap;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunctions;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensitySamplerSet;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.material.MaterialRuleContext;
import net.minecraft.world.level.levelgen.material.MaterialSystem;
import net.minecraft.world.level.levelgen.material.rule.MaterialRule;
import net.minecraft.world.level.levelgen.material.rule.RuleEvaluator;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;

#if MC_VER <= MC_26_3_0
import net.minecraft.world.level.levelgen.WorldGenerationContext;
#else
import net.minecraft.world.level.block.Blocks;
#endif

/**
 * Runs MC's surface rules for individual columns
 * so we can get the correct surface block without generating a chunk.
 */
public final class DhRoughSurfaceBlockFinder
{
	/** used when the ground isn't covered by water */
	public static final int NO_WATER_HEIGHT = Integer.MIN_VALUE;
	
	/** 
	 * Surface rules can replace the top block with air or water (IE swamps),
	 * this is how many blocks down we'll look for something solid.
	 */
	private static final int MAX_BLOCKS_BELOW_SURFACE = 4;
	
	
	private final RandomState randomState;
	private final MaterialSystem materialSystem;
	private final MaterialRule materialRule;
	private final BlockState defaultBlock;
	private final int minHeight;
	
	#if MC_VER <= MC_26_3_0
	private final WorldGenerationContext worldGenContext;
	#endif
	
	
	
	//=============//
	// constructor //
	//=============//
	//region
	
	public DhRoughSurfaceBlockFinder(RandomState randomState, NoiseBasedChunkGenerator generator, LevelHeightAccessor heightAccessor)
	{
		NoiseGeneratorSettings settings = generator.generatorSettings().value();
		
		this.randomState = randomState;
		this.materialRule = settings.materialRule().value();
		this.minHeight = heightAccessor.getMinY();
		
		#if MC_VER <= MC_26_3_0
		this.defaultBlock = settings.defaultBlock();
		this.materialSystem = randomState.surfaceSystem();
		this.worldGenContext = new WorldGenerationContext(generator, heightAccessor);
		#else
		// the surface rules always define a block, so this is just a fallback
		this.defaultBlock = Blocks.STONE.defaultBlockState();
		this.materialSystem = randomState.materialSystem();
		#endif
	}
	
	//endregion
	
	
	
	//================//
	// helper classes //
	//================//
	//region
	
	/** 
	 * Holds the compiled surface rules and the last result. <br>
	 * Should be re-used for multiple columns since compiling the rules is relatively slow. <br>
	 * Not thread safe.
	 */
	public final class Request
	{
		private final MaterialRuleContext ruleContext;
		private final RuleEvaluator ruleEvaluator;
		
		private Holder<Biome> biome;
		
		// results //
		
		public BlockState blockState;
		/** the position directly above the solid surface, may be lower than what was passed in */
		public int surfaceHeight;
		/** the position directly above the water or {@link DhRoughSurfaceBlockFinder#NO_WATER_HEIGHT} */
		public int waterHeight;
		
		
		
		public Request()
		{
			DhRoughSurfaceBlockFinder finder = DhRoughSurfaceBlockFinder.this;
			
			// only used to pre-calculate data for whole chunks, which we don't need
			DensityVolume emptyVolume = new DensityVolume(1, 1, 1, 0, finder.minHeight, 0);
			DensitySamplerSet densitySamplers = finder.createDensitySamplers();
			
			#if MC_VER <= MC_26_3_0
			this.ruleContext = new MaterialRuleContext(
				finder.materialSystem, finder.randomState,
				emptyVolume, densitySamplers,
				(blockPos) -> this.biome,
				finder.worldGenContext,
				/*possibleBiomes*/ null);
			#else
			this.ruleContext = new MaterialRuleContext(
				finder.materialSystem, finder.randomState,
				emptyVolume, densitySamplers,
				(blockX, blockY, blockZ) -> this.biome,
				/*possibleBiomes*/ null);
			#endif
			
			this.ruleEvaluator = finder.materialRule.compile(this.ruleContext);
		}
		
		/**
		 * Populates this object's result variables. 
		 * 
		 * @param surfaceHeight the block position directly above the solid surface
		 * @param waterHeight the block position directly above the water or {@link DhRoughSurfaceBlockFinder#NO_WATER_HEIGHT}
		 * @param gradientX the height difference between the +X and -X blocks
		 * @param gradientZ the height difference between the +Z and -Z blocks
		 */
		public void findSurfaceBlock(
			Holder<Biome> biome,
			int blockX, int blockZ,
			int surfaceHeight, int waterHeight,
			int gradientX, int gradientZ)
		{
			DhRoughSurfaceBlockFinder finder = DhRoughSurfaceBlockFinder.this;
			
			this.biome = biome;
			this.blockState = finder.defaultBlock;
			this.surfaceHeight = surfaceHeight;
			this.waterHeight = waterHeight;
			
			this.ruleContext.updateXZ(blockX, blockZ, gradientX, gradientZ);
			
			for (int depth = 1; depth <= MAX_BLOCKS_BELOW_SURFACE; depth++)
			{
				int blockY = surfaceHeight - depth;
				if (blockY < finder.minHeight)
				{
					return;
				}
				
				// Assume the ground is solid all the way down.
				// If this is too low MC will think this is a cave ceiling and 
				// use blocks that can't fall (IE sandstone instead of sand).
				int stoneDepthBelow = blockY - finder.minHeight + 1;
				this.ruleContext.updateY(depth, stoneDepthBelow, waterHeight, blockY);
				
				BlockState foundState = this.ruleEvaluator.tryApply(blockX, blockY, blockZ);
				if (foundState == null)
				{
					// no rule means the block isn't changed
					foundState = finder.defaultBlock;
				}
				
				
				FluidState fluidState = foundState.getFluidState();
				boolean isWater = fluidState.is(Fluids.WATER);
				if (!foundState.isAir() && !isWater)
				{
					this.blockState = foundState;
					this.surfaceHeight = blockY + 1;
					return;
				}
				
				if (isWater
					&& this.waterHeight == NO_WATER_HEIGHT)
				{
					this.waterHeight = blockY + 1;
				}
				this.surfaceHeight = blockY;
			}
		}
	}
	
	private DensitySamplerSet createDensitySamplers()
	{
		SamplerContext samplerContext = SamplerContext.builder()
			.setUserFields(ContextMap.builder()
				.set(Beardifier.CONTEXT_KEY, Beardifier.EMPTY)
				.build())
			.enableCaches()
			.build();
		DensitySamplerSet densitySamplers = this.randomState.samplersWithContext(samplerContext);
		
		// MC uses the preliminary surface to prevent grass from generating in caves.
		// We only ever look at the surface so this can be skipped, which is good since it's slow to calculate.
		DensityFunction preliminarySurfaceFunction = this.materialSystem.preliminarySurfaceFunction();
		DensitySampler.Bound alwaysBelowSurfaceSampler = densitySamplers.get(DensityFunctions.constant(this.minHeight));
		
		return (densityFunction) -> 
			(densityFunction == preliminarySurfaceFunction) 
				? alwaysBelowSurfaceSampler 
				: densitySamplers.get(densityFunction);
	}
	
	//endregion
	
	
	
}
#endif
