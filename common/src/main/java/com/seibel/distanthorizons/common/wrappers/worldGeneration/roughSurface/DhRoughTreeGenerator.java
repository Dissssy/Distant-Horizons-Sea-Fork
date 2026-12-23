package com.seibel.distanthorizons.common.wrappers.worldGeneration.roughSurface;

#if MC_VER <= MC_26_2_0

/** this only works for MC 26.3 and newer */
public class DhRoughTreeGenerator { }

#else

import com.seibel.distanthorizons.common.wrappers.worldGeneration.mimicObject.RoughWorldGenLevel;
import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.core.logging.DhLogger;
import com.seibel.distanthorizons.core.logging.DhLoggerBuilder;
import it.unimi.dsi.fastutil.ints.IntRBTreeSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.FeatureSorter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.feature.AbstractHugeMushroomFeature;
import net.minecraft.world.level.levelgen.feature.ChorusPlantFeature;
import net.minecraft.world.level.levelgen.feature.CoralTreeFeature;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.HugeFungusFeature;
import net.minecraft.world.level.levelgen.feature.SpikeFeature;
import net.minecraft.world.level.levelgen.feature.TreeFeature;
import net.minecraft.world.level.levelgen.placement.FeaturePlacer;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Generates trees and other large plants without needing chunks. <br><br>
 * 
 * Has two modes: <br>
 * - {@link DhRoughTreeGenerator#generateTrees}: runs MC's tree generation, 
 *      which puts most trees where they should be but gets slow for large areas. <br>
 * - {@link DhRoughTreeGenerator#getCanopy}: re-uses a small area of trees for the whole biome,
 *      which has the correct type and number of trees, but not in the correct position.
 */
public final class DhRoughTreeGenerator
{
	private static final DhLogger LOGGER = new DhLoggerBuilder()
		.name("LOD World Gen - Rough Trees")
		.fileLevelConfig(Config.Common.Logging.logWorldGenEventToFile)
		.build();
	
	/** other steps contain small plants, ores, etc. */
	private static final int[] TREE_STEPS = {
		GenerationStep.Decoration.SURFACE_STRUCTURES.ordinal(), // ice spikes
		GenerationStep.Decoration.VEGETAL_DECORATION.ordinal()
	};
	
	/** how far apart to check for biomes, measured in blocks */
	private static final int BIOME_SAMPLE_SPACING = 8;
	
	
	private final ServerLevel serverLevel;
	private final ChunkGenerator chunkGenerator;
	
	/** contains every feature, not just trees, since MC uses the index when creating random numbers */
	private final List<FeatureSorter.StepFeatureData> featuresPerStep;
	private final Set<PlacedFeature> treeFeatures = new HashSet<>();
	
	private final ConcurrentHashMap<Holder<Biome>, Canopy> canopyByBiome = new ConcurrentHashMap<>();
	
	/** used to prevent logging the same broken feature over and over */
	private final Set<PlacedFeature> loggedFeatures = ConcurrentHashMap.newKeySet();
	
	
	
	//=============//
	// constructor //
	//=============//
	//region
	
	public DhRoughTreeGenerator(ServerLevel serverLevel, ChunkGenerator chunkGenerator)
	{
		this.serverLevel = serverLevel;
		this.chunkGenerator = chunkGenerator;
		
		// this must match ChunkGenerator's constructor, otherwise trees will be in different positions
		this.featuresPerStep = FeatureSorter.buildFeaturesPerStep(
			List.copyOf(chunkGenerator.getBiomeSource().possibleBiomes()),
			(biome) -> chunkGenerator.getBiomeGenerationSettings(biome).features(),
			true);
		
		for (int step : TREE_STEPS)
		{
			if (step < this.featuresPerStep.size())
			{
				for (PlacedFeature placedFeature : this.featuresPerStep.get(step).features())
				{
					if (placedFeature.getFeatures().anyMatch((feature) -> isTree(feature.value())))
					{
						this.treeFeatures.add(placedFeature);
					}
				}
			}
		}
	}
	/** also includes tree sized objects */
	private static boolean isTree(Feature feature)
	{
		if (feature instanceof TreeFeature
			|| feature instanceof AbstractHugeMushroomFeature
			|| feature instanceof HugeFungusFeature
			|| feature instanceof ChorusPlantFeature
			|| feature instanceof SpikeFeature)
		{
			return true;
		}
		
		// mods can add their own tree types, this won't catch everything but is better than nothing 
		return !(feature instanceof CoralTreeFeature)
			&& !feature.getClass().getName().startsWith("net.minecraft.")
			&& feature.getClass().getSimpleName().toLowerCase(Locale.ROOT).contains("tree");
	}
	
	//endregion
	
	
	
	//============//
	// real trees //
	//============//
	//region
	
	/** 
	 * Adds trees to the given level for every chunk in the given area. <br>
	 * Trees can extend outside their chunk, so an extra chunk should be included on each side.
	 */
	public void generateTrees(
		RoughWorldGenLevel level,
		int minChunkX, int minChunkZ, int maxChunkX, int maxChunkZ)
	{
		WorldgenRandom random = new WorldgenRandom(new XoroshiroRandomSource(0L));
		FeaturePlacer featurePlacer = new FeaturePlacer(level, this.chunkGenerator);
		Set<Holder<Biome>> biomes = new HashSet<>();
		
		for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++)
		{
			for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++)
			{
				int minBlockX = chunkX * 16;
				int minBlockZ = chunkZ * 16;
				
				// each feature double checks its biome, 
				// so this just needs to find which ones could be here
				biomes.clear();
				for (int x = 0; x <= 16; x += BIOME_SAMPLE_SPACING)
				{
					for (int z = 0; z <= 16; z += BIOME_SAMPLE_SPACING)
					{
						biomes.add(level.getSurfaceBiome(minBlockX + x, minBlockZ + z));
					}
				}
				
				this.generateTreesInChunk(level, featurePlacer, random, biomes, minBlockX, minBlockZ);
			}
		}
	}
	/** this is based on ChunkGenerator.applyBiomeDecoration() */
	private void generateTreesInChunk(
		RoughWorldGenLevel level, FeaturePlacer featurePlacer, WorldgenRandom random,
		Set<Holder<Biome>> biomes, int minBlockX, int minBlockZ)
	{
		BlockPos origin = new BlockPos(minBlockX, level.getMinY(), minBlockZ);
		long decorationSeed = random.setDecorationSeed(level.getSeed(), minBlockX, minBlockZ);
		
		for (int step : TREE_STEPS)
		{
			if (step >= this.featuresPerStep.size())
			{
				continue;
			}
			FeatureSorter.StepFeatureData stepFeatures = this.featuresPerStep.get(step);
			
			// sorted since MC generates features in order
			IntRBTreeSet featureIndexes = new IntRBTreeSet();
			for (Holder<Biome> biome : biomes)
			{
				for (PlacedFeature feature : this.getTreeFeatures(biome, step))
				{
					featureIndexes.add(stepFeatures.indexMapping().applyAsInt(feature));
				}
			}
			
			for (int featureIndex : featureIndexes)
			{
				PlacedFeature feature = stepFeatures.features().get(featureIndex);
				random.setFeatureSeed(decorationSeed, featureIndex, step);
				try
				{
					featurePlacer.placeWithBiomeCheck(feature, random, origin);
				}
				catch (Exception e)
				{
					// the placer may still have positions queued from the failed feature
					featurePlacer = new FeaturePlacer(level, this.chunkGenerator);
					
					if (this.loggedFeatures.add(feature))
					{
						LOGGER.warn("Unable to generate rough feature [" + feature + "], some may be missing from distant LODs until their chunks are generated. Error: [" + e.getMessage() + "].", e);
					}
				}
			}
		}
	}
	private List<PlacedFeature> getTreeFeatures(Holder<Biome> biome, int step)
	{
		List<HolderSet<PlacedFeature>> biomeFeatures = this.chunkGenerator.getBiomeGenerationSettings(biome).features();
		if (step >= biomeFeatures.size())
		{
			return List.of();
		}
		
		ArrayList<PlacedFeature> features = new ArrayList<>();
		for (Holder<PlacedFeature> feature : biomeFeatures.get(step))
		{
			if (this.treeFeatures.contains(feature.value()))
			{
				features.add(feature.value());
			}
		}
		return features;
	}
	
	//endregion
	
	
	
	//===============//
	// biome canopies //
	//===============//
	//region
	
	/** 
	 * @param groundGetter returns the surface block for a biome at a given position
	 * @return null if the biome doesn't have any trees 
	 */
	@Nullable
	public Canopy getCanopy(Holder<Biome> biome, IBiomeGroundGetter groundGetter)
	{
		Canopy canopy = this.canopyByBiome.get(biome);
		if (canopy == null)
		{
			canopy = this.canopyByBiome.computeIfAbsent(biome, (key) -> this.createCanopy(key, groundGetter));
		}
		return (canopy != Canopy.EMPTY) ? canopy : null;
	}
	private Canopy createCanopy(Holder<Biome> biome, IBiomeGroundGetter groundGetter)
	{
		boolean hasTrees = false;
		for (int step : TREE_STEPS)
		{
			hasTrees |= !this.getTreeFeatures(biome, step).isEmpty();
		}
		if (!hasTrees)
		{
			return Canopy.EMPTY;
		}
		
		
		// flat terrain that only has this biome
		RoughWorldGenLevel level = new RoughWorldGenLevel(
			this.serverLevel, this.chunkGenerator.getSeaLevel(),
			(blockX, blockZ) -> Canopy.GROUND_HEIGHT,
			new WorldgenRandom(new XoroshiroRandomSource(0L)));
		level.setTreeSettings(
			(quartX, quartY, quartZ) -> biome,
			(blockX, blockZ, surfaceHeight) -> groundGetter.getGround(biome, blockX, blockZ, surfaceHeight));
		
		int widthInChunks = Canopy.WIDTH / 16;
		this.generateTrees(level, 0, 0, widthInChunks - 1, widthInChunks - 1);
		
		
		// wrap trees that went over the edge
		// so there aren't gaps when this is repeated
		LongArrayList positions = new LongArrayList(level.getPlacedBlocks().keySet());
		for (int i = 0; i < positions.size(); i++)
		{
			long pos = positions.getLong(i);
			int wrappedX = BlockPos.getX(pos) & (Canopy.WIDTH - 1);
			int wrappedZ = BlockPos.getZ(pos) & (Canopy.WIDTH - 1);
			long wrappedPos = BlockPos.asLong(wrappedX, BlockPos.getY(pos), wrappedZ);
			if (wrappedPos != pos)
			{
				BlockState blockState = level.getPlacedBlocks().remove(pos);
				level.getPlacedBlocks().putIfAbsent(wrappedPos, blockState);
			}
		}
		
		return new Canopy(DhRoughBlockColumn.createColumns(level));
	}
	
	//endregion
	
	
	
	//================//
	// helper classes //
	//================//
	//region
	
	@FunctionalInterface
	public interface IBiomeGroundGetter
	{
		/** @param surfaceHeight the block position directly above the surface */
		BlockState getGround(Holder<Biome> biome, int blockX, int blockZ, int surfaceHeight);
	}
	
	/** A repeating area of trees, all on flat ground. */
	public static final class Canopy
	{
		/** used for biomes that don't have trees */
		private static final Canopy EMPTY = new Canopy(new Long2ObjectOpenHashMap<>());
		
		/** in blocks, must be a power of 2 and a multiple of 16 */
		private static final int WIDTH = 128;
		/** 
		 * The block position directly above the ground. <br>
		 * High enough that surface rules use the biome's normal blocks, IE not a beach. 
		 */
		public static final int GROUND_HEIGHT = 100;
		
		private final Long2ObjectOpenHashMap<DhRoughBlockColumn> columnByPos;
		
		
		
		private Canopy(Long2ObjectOpenHashMap<DhRoughBlockColumn> columnByPos) { this.columnByPos = columnByPos; }
		
		/** 
		 * @return null if there aren't any trees in this column. 
		 *         Heights are relative to {@link Canopy#GROUND_HEIGHT}.
		 */
		@Nullable
		public DhRoughBlockColumn getColumn(int blockX, int blockZ)
		{
			// offset each tile so there isn't an obvious grid
			int tileX = Math.floorDiv(blockX, WIDTH);
			int tileZ = Math.floorDiv(blockZ, WIDTH);
			long hash = (tileX * 341873128712L + tileZ * 132897987541L) * 0x9E3779B97F4A7C15L;
			int offsetX = (int) (hash >>> 57);
			int offsetZ = (int) (hash >>> 50);
			return this.columnByPos.get(ChunkPos.pack(
				(blockX + offsetX) & (WIDTH - 1),
				(blockZ + offsetZ) & (WIDTH - 1)));
		}
	}
	
	//endregion
	
	
	
}
#endif
