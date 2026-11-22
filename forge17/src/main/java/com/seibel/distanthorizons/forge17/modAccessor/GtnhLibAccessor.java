package com.seibel.distanthorizons.forge17.modAccessor;

import com.seibel.distanthorizons.common.wrappers.block.QuadGeometry;
import com.seibel.distanthorizons.common.wrappers.block.TextureAtlasSpriteWrapper;
import com.seibel.distanthorizons.common.wrappers.modAccessor.IGtnhLibCommonAccessor;
import com.seibel.distanthorizons.core.enums.EDhDirection;
import com.seibel.distanthorizons.core.enums.MinecraftTextFormat;

import com.gtnewhorizon.gtnhlib.blockstate.core.BlockPropertyTrait;
import com.gtnewhorizon.gtnhlib.blockstate.core.BlockState;
import com.gtnewhorizon.gtnhlib.blockstate.core.BlockStateFakeWorld;
import com.gtnewhorizon.gtnhlib.blockstate.registry.BlockPropertyRegistry;
import com.gtnewhorizon.gtnhlib.client.model.BlockRenderCapture;
import com.gtnewhorizon.gtnhlib.client.model.WorldContext;
import com.gtnewhorizon.gtnhlib.client.model.baked.BakedModel;
import com.gtnewhorizon.gtnhlib.client.renderer.cel.model.quad.ModelQuadView;
import com.gtnewhorizon.gtnhlib.client.renderer.cel.model.quad.properties.ModelQuadFacing;
import com.gtnewhorizon.gtnhlib.util.AboveHotbarHUD;

import net.minecraft.block.Block;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.biome.BiomeGenBase;
import org.jetbrains.annotations.Nullable;

import java.util.function.BiConsumer;

public class GtnhLibAccessor implements IGtnhLibCommonAccessor
{
	/** creating a world is expensive, so each thread reuses its own */
	private static final ThreadLocal<BlockStateFakeWorld> BLOCK_STATE_FAKE_WORLD = ThreadLocal.withInitial(() -> new BlockStateFakeWorld(0, 0, 0, null));
	
	@Override
	public String getModName() { return "gtnhlib"; }
	
	@Override
	public void renderTextAboveHotbar(String text)
	{ AboveHotbarHUD.renderTextAboveHotbar(MinecraftTextFormat.WHITE + text, 60, true, true); }
	
	@Override
	public boolean hasNonMetaBlockProperties(Block block, int meta)
	{
		boolean[] found = { false };
		BlockPropertyRegistry.getPossibleProperties(block, meta, property ->
		{
			if (!property.hasTrait(BlockPropertyTrait.OnlyNeedsMeta))
			{
				found[0] = true;
			}
		});
		return found[0];
	}
	
	@Override
	public String getBlockStateString(IBlockAccess world, int x, int y, int z)
	{ return BlockPropertyRegistry.getBlockState(world, x, y, z).toString(); }
	
	@Override
	public boolean isBlockStateOutdated(Block block, int meta, String blockStateString)
	{ return BlockPropertyRegistry.isOutdated(block, meta, blockStateString); }
	
	@Override
	public IBlockAccess createBlockStateFakeWorld(int x, int y, int z, Block block, int meta, @Nullable String blockStateString, @Nullable BiomeGenBase biome)
	{
		BlockStateFakeWorld world = BLOCK_STATE_FAKE_WORLD.get();
		world.reset(x, y, z, biome);
		if (blockStateString == null)
		{
			// the block's state with nothing around it, its properties fill in what it needs to render
			world.setBlock(x, y, z, block, meta, 0);
			BlockPropertyRegistry.getBlockState(world, x, y, z).place(world, x, y, z, 0);
		}
		else
		{
			BlockState.fromString(null, blockStateString).place(world, x, y, z, 0);
		}
		return world;
	}
	
	@Override
	public void captureQuads(IBlockAccess world, int x, int y, int z, Block block, BiConsumer<QuadGeometry, EDhDirection> quadConsumer)
	{
		BakedModel model = BlockRenderCapture.capture(world, x, y, z, block);
		
		// the captured model groups its quads by the block side they lie on
		WorldContext context = new WorldContext();
		for (ModelQuadFacing facing : ModelQuadFacing.VALUES)
		{
			context.quadFacing = facing;
			EDhDirection cullDirection = getDhDirection(facing);
			for (ModelQuadView quad : model.getQuads(context))
			{
				QuadGeometry geometry = decodeQuad(quad);
				if (geometry != null)
				{
					quadConsumer.accept(geometry, cullDirection);
				}
			}
		}
	}
	
	/** @return null if the quad has no sprite */
	@Nullable
	private static QuadGeometry decodeQuad(ModelQuadView quad)
	{
		QuadGeometry geometry = new QuadGeometry();
		
		geometry.sprite = (TextureAtlasSprite) quad.celeritas$getSprite();
		if (geometry.sprite == null)
		{
			return null;
		}
		
		float minU = TextureAtlasSpriteWrapper.getMinU(geometry.sprite);
		float maxU = TextureAtlasSpriteWrapper.getMaxU(geometry.sprite);
		float minV = TextureAtlasSpriteWrapper.getMinV(geometry.sprite);
		float maxV = TextureAtlasSpriteWrapper.getMaxV(geometry.sprite);
		for (int vertexIndex = 0; vertexIndex < 4; vertexIndex++)
		{
			geometry.xByVertex[vertexIndex] = quad.getX(vertexIndex);
			geometry.yByVertex[vertexIndex] = quad.getY(vertexIndex);
			geometry.zByVertex[vertexIndex] = quad.getZ(vertexIndex);
			
			// vertex UVs are texture atlas coordinates and
			// need to be converted into sprite local coordinates
			geometry.spriteUByVertex[vertexIndex] = (maxU != minU) ? ((quad.getTexU(vertexIndex) - minU) / (maxU - minU)) : 0.0f;
			geometry.spriteVByVertex[vertexIndex] = (maxV != minV) ? ((quad.getTexV(vertexIndex) - minV) / (maxV - minV)) : 0.0f;
		}
		
		geometry.tinted = quad.hasColor();
		// unshaded quads (IE crossed squares) are as bright as faces pointing up
		if (!quad.hasDirectionalShading())
		{
			geometry.shadeDirectionOverride = EDhDirection.UP;
		}
		return geometry;
	}
	
	/** @return null for quads inside the block */
	@Nullable
	private static EDhDirection getDhDirection(ModelQuadFacing facing)
	{
		switch (facing)
		{
			case NEG_Y: return EDhDirection.DOWN;
			case POS_Y: return EDhDirection.UP;
			case NEG_Z: return EDhDirection.NORTH;
			case POS_Z: return EDhDirection.SOUTH;
			case NEG_X: return EDhDirection.WEST;
			case POS_X: return EDhDirection.EAST;
			default: return null;
		}
	}
	
}
