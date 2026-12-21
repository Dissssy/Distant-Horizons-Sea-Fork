package com.seibel.distanthorizons.common.wrappers.worldGeneration;

#if MC_VER <= MC_26_2_0

/** this only works for MC 26.3 and newer */
public class RoughStructureGenerator { }

#else

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.seibel.distanthorizons.common.wrappers.worldGeneration.mimicObject.RoughHeightChunkGenerator;
import com.seibel.distanthorizons.common.wrappers.worldGeneration.mimicObject.RoughWorldGenLevel;
import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.core.logging.DhLogger;
import com.seibel.distanthorizons.core.logging.DhLoggerBuilder;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Finds and generates structures without needing chunks. <br><br>
 * 
 * MC decides where a structure goes based on the world seed, biome, and terrain height, 
 * all of which can be calculated for a single position. 
 * This means structures should be in the same position as the real one, 
 * although small details may be different.
 */
public final class RoughStructureGenerator
{
	private static final DhLogger LOGGER = new DhLoggerBuilder()
		.name("LOD World Gen - Rough Structures")
		.fileLevelConfig(Config.Common.Logging.logWorldGenEventToFile)
		.build();
	
	/** MC doesn't allow structures to go farther than this from where they start */
	private static final int MAX_STRUCTURE_CHUNK_RADIUS = 8;
	/** some structures place blocks slightly outside their bounding box (IE netherrack around ruined portals) */
	private static final int BOUNDING_BOX_PADDING = 16;
	
	/** 
	 * MC's structure templates are shared between levels and aren't thread safe,
	 * so only one structure can be generated at a time.
	 */
	private static final ReentrantLock GENERATE_LOCK = new ReentrantLock();
	
	
	private final ServerLevel serverLevel;
	private final ChunkGenerator chunkGenerator;
	private final ChunkGeneratorStructureState structureState;
	private final StructureTemplateManager templateManager;
	private final RoughWorldGenLevel.IHeightGetter heightGetter;
	
	/** only contains structures that are visible on the surface */
	private final List<Holder<StructureSet>> surfaceStructureSets;
	
	/** 
	 * Structures generally cover multiple LODs, so they need to be re-used. 
	 * Positions where nothing could generate are also stored since that's slow to check.
	 */
	private final Cache<StructureKey, RoughStructure> structureCache = CacheBuilder.newBuilder()
		.expireAfterAccess(2, TimeUnit.MINUTES)
		.maximumWeight(1_000_000)
		.weigher((StructureKey key, RoughStructure structure) -> structure.getBlockCount() + 100)
		.build();
	
	/** used to prevent logging the same broken structure over and over */
	private final Set<String> loggedErrors = ConcurrentHashMap.newKeySet();
	
	
	
	//=============//
	// constructor //
	//=============//
	//region
	
	public RoughStructureGenerator(
		ServerLevel serverLevel, ChunkGenerator chunkGenerator, 
		ChunkGeneratorStructureState structureState, StructureTemplateManager templateManager,
		RoughWorldGenLevel.IHeightGetter heightGetter)
	{
		this.serverLevel = serverLevel;
		this.chunkGenerator = chunkGenerator;
		this.structureState = structureState;
		this.templateManager = templateManager;
		this.heightGetter = heightGetter;
		
		ArrayList<Holder<StructureSet>> surfaceSets = new ArrayList<>();
		for (Holder<StructureSet> set : structureState.possibleStructureSets())
		{
			// strongholds are listed as a surface structure even though they're underground
			// and finding them is very slow
			boolean isStronghold = (set.value().placement() instanceof ConcentricRingsStructurePlacement);
			if (!isStronghold
				&& set.value().structures().stream().anyMatch((entry) -> isSurfaceStructure(entry.structure().value())))
			{
				surfaceSets.add(set);
			}
		}
		this.surfaceStructureSets = surfaceSets;
	}
	private static boolean isSurfaceStructure(Structure structure) { return structure.step() == GenerationStep.Decoration.SURFACE_STRUCTURES; }
	
	//endregion
	
	
	
	//=================//
	// structure logic //
	//=================//
	//region
	
	/** 
	 * Finds every surface structure that may have blocks in the given area. 
	 * All positions are inclusive.
	 */
	public List<RoughStructure> getStructures(int minBlockX, int minBlockZ, int maxBlockX, int maxBlockZ)
	{
		int minChunkX = (minBlockX >> 4) - MAX_STRUCTURE_CHUNK_RADIUS;
		int minChunkZ = (minBlockZ >> 4) - MAX_STRUCTURE_CHUNK_RADIUS;
		int maxChunkX = (maxBlockX >> 4) + MAX_STRUCTURE_CHUNK_RADIUS;
		int maxChunkZ = (maxBlockZ >> 4) + MAX_STRUCTURE_CHUNK_RADIUS;
		
		List<RoughStructure> structures = new ArrayList<>();
		for (Holder<StructureSet> set : this.surfaceStructureSets)
		{
			StructurePlacement placement = set.value().placement();
			if (placement instanceof RandomSpreadStructurePlacement spreadPlacement)
			{
				// there's only one possible chunk in each grid cell,
				// so we don't need to check every chunk
				int spacing = spreadPlacement.spacing();
				for (int cellX = Math.floorDiv(minChunkX, spacing); cellX <= Math.floorDiv(maxChunkX, spacing); cellX++)
				{
					for (int cellZ = Math.floorDiv(minChunkZ, spacing); cellZ <= Math.floorDiv(maxChunkZ, spacing); cellZ++)
					{
						ChunkPos chunkPos = spreadPlacement.getPotentialStructureChunk(this.structureState.getLevelSeed(), cellX * spacing, cellZ * spacing);
						if (chunkPos.x() >= minChunkX && chunkPos.x() <= maxChunkX
							&& chunkPos.z() >= minChunkZ && chunkPos.z() <= maxChunkZ)
						{
							this.tryAddStructure(structures, set, chunkPos, minBlockX, minBlockZ, maxBlockX, maxBlockZ);
						}
					}
				}
			}
			else
			{
				for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++)
				{
					for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++)
					{
						this.tryAddStructure(structures, set, new ChunkPos(chunkX, chunkZ), minBlockX, minBlockZ, maxBlockX, maxBlockZ);
					}
				}
			}
		}
		return structures;
	}
	private void tryAddStructure(
		List<RoughStructure> structures, 
		Holder<StructureSet> set, ChunkPos chunkPos,
		int minBlockX, int minBlockZ, int maxBlockX, int maxBlockZ)
	{
		if (!set.value().placement().isStructureChunk(this.structureState, chunkPos.x(), chunkPos.z()))
		{
			return;
		}
		
		RoughStructure structure = this.getOrGenerate(set, chunkPos);
		if (structure.intersects(minBlockX, minBlockZ, maxBlockX, maxBlockZ))
		{
			structures.add(structure);
		}
	}
	
	private RoughStructure getOrGenerate(Holder<StructureSet> set, ChunkPos chunkPos)
	{
		StructureKey key = new StructureKey(set.value(), chunkPos);
		RoughStructure structure = this.structureCache.getIfPresent(key);
		if (structure != null)
		{
			return structure;
		}
		
		GENERATE_LOCK.lock();
		try
		{
			// another thread may have finished this structure while we were waiting
			structure = this.structureCache.getIfPresent(key);
			if (structure == null)
			{
				try
				{
					HeightGrid heightGrid = new HeightGrid(this.heightGetter, this.serverLevel.getMinY());
					StructureStart start = this.createStart(set.value(), chunkPos, heightGrid);
					structure = (start != null) ? this.placeStructure(start, chunkPos, heightGrid) : RoughStructure.EMPTY;
				}
				catch (Exception e)
				{
					this.logErrorOnce("structure set [" + set.getRegisteredName() + "]", e);
					structure = RoughStructure.EMPTY;
				}
				
				this.structureCache.put(key, structure);
			}
			return structure;
		}
		finally
		{
			GENERATE_LOCK.unlock();
		}
	}
	
	/** 
	 * Decides which structure to use and where each of its pieces go. 
	 * 
	 * @return null if nothing can generate here 
	 */
	@Nullable
	private StructureStart createStart(StructureSet set, ChunkPos chunkPos, HeightGrid heightGrid)
	{
		ChunkGenerator roughGenerator = new RoughHeightChunkGenerator(this.chunkGenerator, heightGrid);
		Climate.Sampler climateSampler = this.structureState.randomState().createClimateSampler(SamplerContext.builder().enableCaches().build());
		
		#if MC_VER <= MC_26_3_0
		// this must match ChunkGenerator.createStructures()
		// otherwise we'd pick different structures
		ArrayList<StructureSet.StructureSelectionEntry> options = new ArrayList<>(set.structures());
		WorldgenRandom random = new WorldgenRandom(new LegacyRandomSource(0L));
		random.setLargeFeatureSeed(this.structureState.getLevelSeed(), chunkPos.x(), chunkPos.z());
		
		int totalWeight = 0;
		for (StructureSet.StructureSelectionEntry option : options)
		{
			totalWeight += option.weight();
		}
		
		while (!options.isEmpty())
		{
			int index = 0;
			if (set.structures().size() > 1)
			{
				int choice = random.nextInt(totalWeight);
				for (StructureSet.StructureSelectionEntry option : options)
				{
					choice -= option.weight();
					if (choice < 0)
					{
						break;
					}
					index++;
				}
			}
			
			StructureSet.StructureSelectionEntry selected = options.remove(index);
			totalWeight -= selected.weight();
			
			Structure structure = selected.structure().value();
			StructureStart start = structure.generate(
				selected.structure(), this.serverLevel.dimension(), this.serverLevel.registryAccess(),
				roughGenerator, roughGenerator.getBiomeSource(), climateSampler, 
				this.structureState.randomState(), this.templateManager, this.structureState.getLevelSeed(),
				chunkPos, /*references*/ 0, this.serverLevel, structure.biomes()::contains);
			if (start.isValid())
			{
				return isSurfaceStructure(structure) ? start : null;
			}
		}
		return null;
		#else
		StructureStart start = set.tryGenerateStartInChunk(
			roughGenerator, this.serverLevel.registryAccess(),
			this.structureState, chunkPos, this.serverLevel, 
			this.templateManager, this.serverLevel.dimension(), climateSampler);
		return (start != null && isSurfaceStructure(start.getStructure())) ? start : null;
		#endif
	}
	
	private RoughStructure placeStructure(StructureStart start, ChunkPos chunkPos, HeightGrid heightGrid)
	{
		List<StructurePiece> pieces = start.getPieces();
		BoundingBox startBox = start.getBoundingBox();
		// MC normally places one chunk at a time, but we want the whole thing
		BoundingBox placementBox = new BoundingBox(
			startBox.minX() - BOUNDING_BOX_PADDING, this.serverLevel.getMinY() + 1, startBox.minZ() - BOUNDING_BOX_PADDING,
			startBox.maxX() + BOUNDING_BOX_PADDING, this.serverLevel.getMaxY(), startBox.maxZ() + BOUNDING_BOX_PADDING);
		
		WorldgenRandom random = new WorldgenRandom(new LegacyRandomSource(0L));
		random.setLargeFeatureSeed(this.structureState.getLevelSeed(), chunkPos.x(), chunkPos.z());
		
		RoughStructure roughStructure = RoughStructure.createWithoutBlocks(start, placementBox);
		RoughWorldGenLevel level = new RoughWorldGenLevel(
			this.serverLevel, this.chunkGenerator.getSeaLevel(),
			(blockX, blockZ) -> roughStructure.getAdjustedTerrainHeight(blockX, blockZ, heightGrid.getHeight(blockX, blockZ)),
			random);
		
		// this is the same as StructureStart.placeInChunk()
		// except one broken piece won't prevent the rest from generating
		StructureManager structureManager = this.serverLevel.structureManager();
		BoundingBox firstBox = pieces.get(0).getBoundingBox();
		BlockPos referencePos = new BlockPos(firstBox.getCenter().getX(), firstBox.minY(), firstBox.getCenter().getZ());
		for (StructurePiece piece : pieces)
		{
			try
			{
				piece.postProcess(level, structureManager, this.chunkGenerator, random, placementBox, chunkPos, referencePos);
			}
			catch (Exception e)
			{
				this.logErrorOnce("structure piece [" + piece.getClass().getName() + "]", e);
			}
		}
		
		try
		{
			start.getStructure().afterPlace(level, structureManager, this.chunkGenerator, random, placementBox, chunkPos, new PiecesContainer(pieces));
		}
		catch (Exception e)
		{
			this.logErrorOnce("structure [" + start.getStructure().getClass().getName() + "]", e);
		}
		
		roughStructure.setBlocks(level);
		return roughStructure;
	}
	
	private void logErrorOnce(String name, Exception e)
	{
		if (this.loggedErrors.add(name))
		{
			LOGGER.warn("Unable to fully generate rough " + name + ", it may be missing from distant LODs until its chunks are generated. Error: [" + e.getMessage() + "].", e);
		}
	}
	
	//endregion
	
	
	
	//================//
	// helper classes //
	//================//
	//region
	
	/** 
	 * Finds the terrain height every few blocks and interpolates the rest,
	 * since structures need the height for thousands of columns. <br>
	 * Not thread safe.
	 */
	private static final class HeightGrid implements RoughWorldGenLevel.IHeightGetter
	{
		/** MC's terrain noise is also interpolated every 4 blocks, so this doesn't lose much detail */
		private static final int SPACING = 4;
		private static final int HEIGHT_NOT_FOUND = Integer.MIN_VALUE;
		
		private final RoughWorldGenLevel.IHeightGetter parent;
		private final int levelMinHeight;
		private final Long2IntOpenHashMap heightByPos = new Long2IntOpenHashMap();
		
		
		
		private HeightGrid(RoughWorldGenLevel.IHeightGetter parent, int levelMinHeight)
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
	
	private record StructureKey(StructureSet set, ChunkPos chunkPos)
	{
		// structure sets contain a lot of data, so comparing them by value would be slow
		@Override
		public boolean equals(Object other)
		{
			return other instanceof StructureKey otherKey
				&& this.set == otherKey.set
				&& this.chunkPos.equals(otherKey.chunkPos);
		}
		@Override
		public int hashCode() { return System.identityHashCode(this.set) * 31 + this.chunkPos.hashCode(); }
	}
	
	//endregion
	
	
	
}
#endif
