package com.seibel.distanthorizons.common.wrappers.worldGeneration.mimicObject;

#if MC_VER <= MC_26_2_0

/** this only works for MC 26.3 and newer */
public class RoughWorldGenLevel { }

#else

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.DifficultyInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.ticks.BlackholeTickAccess;
import net.minecraft.world.ticks.LevelTickAccess;
import net.minecraft.world.attribute.EnvironmentAttributeReader;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;

/**
 * A fake level that doesn't have any chunks. <br><br>
 * 
 * The terrain is defined by a height function (solid below the surface, water up to sea level) 
 * and any blocks MC places are stored so they can be put into LODs. <br>
 * This lets us run MC's structure logic without generating the chunks they're in. <br><br>
 * 
 * Not thread safe.
 */
public class RoughWorldGenLevel implements WorldGenLevel
{
	private static final int HEIGHT_NOT_FOUND = Integer.MIN_VALUE;
	
	private static final BlockState AIR = Blocks.AIR.defaultBlockState();
	private static final BlockState WATER = Blocks.WATER.defaultBlockState();
	private static final BlockState GROUND = Blocks.STONE.defaultBlockState();
	
	
	private final ServerLevel serverLevel;
	private final IHeightGetter heightGetter;
	private final RandomSource random;
	private BiomeManager biomeManager;
	private final int seaLevel;
	private final int minY;
	private final int height;
	
	private final Long2IntOpenHashMap heightByColumn = new Long2IntOpenHashMap();
	/** keys are from {@link BlockPos#asLong()} */
	private final Long2ObjectOpenHashMap<BlockState> placedBlocks = new Long2ObjectOpenHashMap<>();
	
	/** null if the ground and biomes don't matter */
	@Nullable
	private IGroundGetter groundGetter = null;
	@Nullable
	private IBiomeGetter biomeGetter = null;
	private final Long2ObjectOpenHashMap<BlockState> groundByColumn = new Long2ObjectOpenHashMap<>();
	/** the block position directly above the highest placed block, only used for trees */
	private final Long2IntOpenHashMap placedHeightByColumn = new Long2IntOpenHashMap();
	/** same as {@link RoughWorldGenLevel#placedHeightByColumn} but ignores leaves */
	private final Long2IntOpenHashMap placedHeightNoLeavesByColumn = new Long2IntOpenHashMap();
	
	/** some structures require a chunk object, even though they don't use its blocks */
	@Nullable
	private ProtoChunk emptyChunk = null;
	private long subTickCount = 0;
	
	
	
	//=============//
	// constructor //
	//=============//
	//region
	
	public RoughWorldGenLevel(ServerLevel serverLevel, int seaLevel, IHeightGetter heightGetter, RandomSource random)
	{
		this.serverLevel = serverLevel;
		this.seaLevel = seaLevel;
		this.heightGetter = heightGetter;
		this.random = random;
		this.minY = serverLevel.getMinY();
		this.height = serverLevel.getHeight();
		this.heightByColumn.defaultReturnValue(HEIGHT_NOT_FOUND);
		this.placedHeightByColumn.defaultReturnValue(HEIGHT_NOT_FOUND);
		this.placedHeightNoLeavesByColumn.defaultReturnValue(HEIGHT_NOT_FOUND);
		
		#if MC_VER <= MC_26_3_0
		this.biomeManager = new BiomeManager(serverLevel::getUncachedNoiseBiome, BiomeManager.obfuscateSeed(serverLevel.getSeed()));
		#else
		this.biomeManager = new BiomeManager(serverLevel::getUncachedBiome, BiomeManager.obfuscateSeed(serverLevel.getSeed()));
		#endif
	}
	
	/** 
	 * Trees need to know what they're growing on and,
	 * unlike structures, can't be placed on top of each other.
	 */
	public void setTreeSettings(IBiomeGetter biomeGetter, IGroundGetter groundGetter)
	{
		this.biomeGetter = biomeGetter;
		this.groundGetter = groundGetter;
		this.biomeManager = new BiomeManager(biomeGetter::getNoiseBiome, BiomeManager.obfuscateSeed(this.serverLevel.getSeed()));
	}
	
	//endregion
	
	
	
	//=========//
	// getters //
	//=========//
	//region
	
	/** 
	 * Every block MC placed, including air. <br>
	 * Keys are from {@link BlockPos#asLong()} 
	 */
	public Long2ObjectOpenHashMap<BlockState> getPlacedBlocks() { return this.placedBlocks; }
	
	/** @return the block position directly above the terrain, ignores water and placed blocks */
	public int getTerrainHeight(int blockX, int blockZ)
	{
		long columnKey = ChunkPos.pack(blockX, blockZ);
		int terrainHeight = this.heightByColumn.get(columnKey);
		if (terrainHeight == HEIGHT_NOT_FOUND)
		{
			terrainHeight = this.heightGetter.getHeight(blockX, blockZ);
			this.heightByColumn.put(columnKey, terrainHeight);
		}
		return terrainHeight;
	}
	
	/** should only be called after {@link RoughWorldGenLevel#setTreeSettings} */
	public Holder<Biome> getSurfaceBiome(int blockX, int blockZ)
	{ return this.biomeGetter.getNoiseBiome(blockX >> 2, this.getTerrainHeight(blockX, blockZ) >> 2, blockZ >> 2); }
	
	private BlockState getGround(int blockX, int blockZ, int terrainHeight)
	{
		if (this.groundGetter == null)
		{
			return GROUND;
		}
		
		long columnKey = ChunkPos.pack(blockX, blockZ);
		BlockState ground = this.groundByColumn.get(columnKey);
		if (ground == null)
		{
			ground = this.groundGetter.getGround(blockX, blockZ, terrainHeight);
			this.groundByColumn.put(columnKey, ground);
		}
		return ground;
	}
	
	//endregion
	
	
	
	//========//
	// blocks //
	//========//
	//region
	
	@Override
	public BlockState getBlockState(BlockPos pos)
	{
		BlockState placedState = this.placedBlocks.get(pos.asLong());
		if (placedState != null)
		{
			return placedState;
		}
		
		int blockY = pos.getY();
		if (blockY < this.minY || blockY >= this.minY + this.height)
		{
			return AIR;
		}
		
		int terrainHeight = this.getTerrainHeight(pos.getX(), pos.getZ());
		if (blockY < terrainHeight)
		{
			return (blockY == terrainHeight - 1) ? this.getGround(pos.getX(), pos.getZ(), terrainHeight) : GROUND;
		}
		else
		{
			return (blockY < this.seaLevel) ? WATER : AIR;
		}
	}
	
	@Override
	public boolean setBlock(BlockPos pos, BlockState blockState, int updateFlags, int updateLimit)
	{
		int blockY = pos.getY();
		if (blockY < this.minY || blockY >= this.minY + this.height)
		{
			return false;
		}
		
		this.placedBlocks.put(pos.asLong(), blockState);
		
		if (this.groundGetter != null
			&& Heightmap.Types.OCEAN_FLOOR.isOpaque().test(blockState))
		{
			long columnKey = ChunkPos.pack(pos.getX(), pos.getZ());
			if (blockY >= this.placedHeightByColumn.get(columnKey))
			{
				this.placedHeightByColumn.put(columnKey, blockY + 1);
			}
			if (blockY >= this.placedHeightNoLeavesByColumn.get(columnKey)
				&& Heightmap.Types.MOTION_BLOCKING_NO_LEAVES.isOpaque().test(blockState))
			{
				this.placedHeightNoLeavesByColumn.put(columnKey, blockY + 1);
			}
		}
		return true;
	}
	
	@Override
	public boolean removeBlock(BlockPos pos, boolean movedByPiston) { return this.setBlock(pos, AIR, Block.UPDATE_ALL, 0); }
	@Override
	public boolean destroyBlock(BlockPos pos, boolean dropResources, @Nullable Entity breaker, int updateLimit) { return this.setBlock(pos, AIR, Block.UPDATE_ALL, updateLimit); }
	
	@Override
	public FluidState getFluidState(BlockPos pos) { return this.getBlockState(pos).getFluidState(); }
	@Override
	public boolean isStateAtPosition(BlockPos pos, Predicate<BlockState> predicate) { return predicate.test(this.getBlockState(pos)); }
	@Override
	public boolean isFluidAtPosition(BlockPos pos, Predicate<FluidState> predicate) { return predicate.test(this.getFluidState(pos)); }
	
	/** LODs don't need block entities, so chest contents and the like can be ignored */
	@Nullable
	@Override
	public BlockEntity getBlockEntity(BlockPos pos) { return null; }
	
	/** 
	 * Placed blocks are ignored for structures since they
	 * should be placed relative to the terrain, not each other. 
	 */
	@Override
	public int getHeight(Heightmap.Types type, int blockX, int blockZ)
	{
		Long2IntOpenHashMap placedHeights = (type == Heightmap.Types.MOTION_BLOCKING_NO_LEAVES) ? this.placedHeightNoLeavesByColumn : this.placedHeightByColumn;
		int terrainHeight = Math.max(
			this.getTerrainHeight(blockX, blockZ),
			placedHeights.get(ChunkPos.pack(blockX, blockZ))); // always the lowest possible height for structures
		boolean ignoreWater = (type == Heightmap.Types.OCEAN_FLOOR || type == Heightmap.Types.OCEAN_FLOOR_WG);
		return ignoreWater ? terrainHeight : Math.max(terrainHeight, this.seaLevel);
	}
	
	//endregion
	
	
	
	//========//
	// chunks //
	//========//
	//region
	
	@Nullable
	@Override
	public ChunkAccess getChunk(int chunkX, int chunkZ, ChunkStatus targetStatus, boolean loadOrGenerate)
	{
		if (!loadOrGenerate)
		{
			return null;
		}
		
		if (this.emptyChunk == null)
		{
			this.emptyChunk = new ProtoChunk(new ChunkPos(chunkX, chunkZ), UpgradeData.EMPTY, this, this.serverLevel.palettedContainerFactory(), null);
		}
		return this.emptyChunk;
	}
	
	#if MC_VER <= MC_26_3_0
	@Override
	public BiomeManager getBiomeManager() { return this.biomeManager; }
	
	@Override
	public Holder<Biome> getUncachedNoiseBiome(int quartX, int quartY, int quartZ) { return this.serverLevel.getUncachedNoiseBiome(quartX, quartY, quartZ); }
	#else
	@Override
	public Holder<Biome> getUncachedBiome(int quartX, int quartY, int quartZ) { return this.serverLevel.getUncachedBiome(quartX, quartY, quartZ); }
	#endif
	
	//endregion
	
	
	
	//==================//
	// level properties //
	//==================//
	//region
	
	@Override
	public ServerLevel getLevel() { return this.serverLevel; }
	@Nullable
	@Override
	public MinecraftServer getServer() { return this.serverLevel.getServer(); }
	@Override
	public ChunkSource getChunkSource() { return this.serverLevel.getChunkSource(); }
	@Override
	public RegistryAccess registryAccess() { return this.serverLevel.registryAccess(); }
	@Override
	public FeatureFlagSet enabledFeatures() { return this.serverLevel.enabledFeatures(); }
	@Override
	public LevelData getLevelData() { return this.serverLevel.getLevelData(); }
	@Override
	public DimensionType dimensionType() { return this.serverLevel.dimensionType(); }
	@Override
	public EnvironmentAttributeReader environmentAttributes() { return EnvironmentAttributeReader.EMPTY; }
	@Override
	public WorldBorder getWorldBorder() { return this.serverLevel.getWorldBorder(); }
	@Override
	public LevelLightEngine getLightEngine() { return this.serverLevel.getLightEngine(); }
	/** 
	 * MC generates features before lighting, so everything is dark. <br>
	 * These also prevent us from accessing the server's lighting on the wrong thread. 
	 */
	@Override
	public int getBrightness(LightLayer layer, BlockPos pos) { return 0; }
	@Override
	public int getRawBrightness(BlockPos pos, int darkening) { return 0; }
	@Override
	public DifficultyInstance getCurrentDifficultyAt(BlockPos pos) { return new DifficultyInstance(this.serverLevel.getDifficulty(), 0L, 0L, 0.0f); }
	
	@Override
	public long getSeed() { return this.serverLevel.getSeed(); }
	@Override
	public RandomSource getRandom() { return this.random; }
	@Override
	public int getSeaLevel() { return this.seaLevel; }
	@Override
	public int getMinY() { return this.minY; }
	@Override
	public int getHeight() { return this.height; }
	@Override
	public int getSkyDarken() { return 0; }
	@Override
	public boolean isClientSide() { return false; }
	
	//endregion
	
	
	
	//================//
	// ignored events //
	//================//
	//region
	
	@Override
	public LevelTickAccess<Block> getBlockTicks() { return BlackholeTickAccess.emptyLevelList(); }
	@Override
	public LevelTickAccess<Fluid> getFluidTicks() { return BlackholeTickAccess.emptyLevelList(); }
	@Override
	public long nextSubTickCount() { return this.subTickCount++; }
	
	@Override
	public boolean addFreshEntity(Entity entity) { return false; }
	@Override
	public void addFreshEntityWithPassengers(Entity entity) { }
	@Override
	public <T extends Entity> List<T> getEntities(EntityTypeTest<Entity, T> type, AABB boundingBox, Predicate<? super T> selector) { return Collections.emptyList(); }
	@Override
	public List<Entity> getEntities(@Nullable Entity except, AABB boundingBox, @Nullable Predicate<? super Entity> selector) { return Collections.emptyList(); }
	@Override
	public List<? extends Player> players() { return Collections.emptyList(); }
	
	@Override
	public void playSound(@Nullable Entity except, BlockPos pos, SoundEvent sound, SoundSource source, float volume, float pitch) { }
	@Override
	public void addParticle(ParticleOptions particle, double x, double y, double z, double velX, double velY, double velZ) { }
	@Override
	public void levelEvent(@Nullable Entity source, int type, BlockPos pos, int data) { }
	@Override
	public void gameEvent(Holder<GameEvent> gameEvent, Vec3 position, GameEvent.Context context) { }
	
	//endregion
	
	
	
	//================//
	// helper classes //
	//================//
	//region
	
	@FunctionalInterface
	public interface IHeightGetter
	{
		/** @return the block position directly above the solid surface */
		int getHeight(int blockX, int blockZ);
	}
	
	@FunctionalInterface
	public interface IGroundGetter
	{
		/** 
		 * @param surfaceHeight the block position directly above the surface 
		 * @return the block at the top of the terrain
		 */
		BlockState getGround(int blockX, int blockZ, int surfaceHeight);
	}
	
	/** wraps MC's biome lookup, whose class name changes between MC versions */
	@FunctionalInterface
	public interface IBiomeGetter
	{
		/** positions are in quarts, IE block position / 4 */
		Holder<Biome> getNoiseBiome(int quartX, int quartY, int quartZ);
	}
	
	//endregion
	
	
	
}
#endif
