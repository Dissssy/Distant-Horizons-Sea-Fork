package com.seibel.distanthorizons.forge17.modAccessor;

import com.gtnewhorizon.gtnhlib.blockstate.core.BlockProperty;
import com.gtnewhorizon.gtnhlib.blockstate.core.BlockPropertyTrait;
import com.gtnewhorizon.gtnhlib.blockstate.core.BlockStateFakeWorld;
import com.gtnewhorizon.gtnhlib.blockstate.core.InvalidPropertyTextException;
import com.gtnewhorizon.gtnhlib.blockstate.registry.BlockPropertyRegistry;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.World;
import thaumcraft.common.blocks.BlockWarded;
import thaumcraft.common.tiles.TileWarded;

import java.lang.reflect.Type;

/**
 * GTNHLib block state property for Thaumcraft's warded blocks: {@code block}, the registry name of the block they show.
 * Warded blocks render the block stored in their tile entity, with their own meta, which is the shown block's.
 * It's saved with the LODs like a flower pot's plant, so the LODs show the stored block.
 *
 * <p>
 * It can only be set in a {@link BlockStateFakeWorld}, so it can't disguise blocks. In other worlds setting it does
 * nothing.
 */
public class ThaumcraftWardedProperty implements BlockProperty<String>
{
	/** what the warded block renders without a stored block */
	private static final Block DEFAULT_BLOCK = Blocks.stone;

	public static void register() { BlockPropertyRegistry.registerProperty(BlockWarded.class, new ThaumcraftWardedProperty()); }

	@Override
	public String getName() { return "block"; }

	@Override
	public Type getType() { return String.class; }

	@Override
	public boolean hasTrait(BlockPropertyTrait trait)
	{
		switch (trait)
		{
			case SupportsWorld:
			case WorldMutable:
				return true;
			default:
				return false;
		}
	}

	@Override
	public String getValue(IBlockAccess world, int x, int y, int z)
	{
		TileEntity tile = world.getTileEntity(x, y, z);
		Block block = (tile instanceof TileWarded && ((TileWarded) tile).block != null) ? ((TileWarded) tile).block : DEFAULT_BLOCK;
		return Block.blockRegistry.getNameForObject(block);
	}

	/** the tile entity gives the renderer the block, the meta is already the warded block's */
	@Override
	public void setValue(World world, int x, int y, int z, String value)
	{
		if (!(world instanceof BlockStateFakeWorld))
		{
			return;
		}

		Block block = Block.getBlockFromName(value);
		if (block == null)
		{
			return;
		}

		TileEntity tile = world.getTileEntity(x, y, z);
		TileWarded warded;
		if (tile instanceof TileWarded)
		{
			warded = (TileWarded) tile;
		}
		else
		{
			warded = new TileWarded();
			world.setTileEntity(x, y, z, warded);
		}
		warded.block = block;
		warded.blockMd = (byte) world.getBlockMetadata(x, y, z);
	}

	@Override
	public String stringify(String value) { return value; }

	@Override
	public String parse(String text) throws InvalidPropertyTextException
	{
		if (Block.getBlockFromName(text) == null)
		{
			throw new InvalidPropertyTextException("Unknown block: '" + text + "'");
		}
		return text;
	}

}
