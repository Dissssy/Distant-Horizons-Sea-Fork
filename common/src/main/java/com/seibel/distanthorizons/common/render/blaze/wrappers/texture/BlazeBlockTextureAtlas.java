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

package com.seibel.distanthorizons.common.render.blaze.wrappers.texture;

#if MC_VER <= MC_1_21_10
public class BlazeBlockTextureAtlas {}

#else

import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiBlockTextureAtlas;
import com.seibel.distanthorizons.core.dataObjects.render.textures.BlockRenderRegistry;
import com.seibel.distanthorizons.core.render.DhBlockTextureAtlasUploadHandler;
import com.seibel.distanthorizons.coreapi.util.BitShiftUtil;

import java.nio.ByteBuffer;

/**
 * The Blaze3D equivalent of the OpenGL block texture atlas. <br><br>
 *
 * Blaze3D doesn't support array textures yet, so unlike the OpenGL atlas
 * the tiles are packed into a 2D grid texture
 * with {@link DhBlockTextureAtlasUploadHandler#TILES_PER_ROW} tiles per row,
 * growing downward as more tiles are registered.
 * The fragment shader locates a tile via its id and the texture's size,
 * so no extra uniforms are needed.
 *
 * @see BlockRenderRegistry
 * @see com.seibel.distanthorizons.common.render.openGl.terrain.GlBlockTextureAtlas
 */
public class BlazeBlockTextureAtlas implements IDhApiBlockTextureAtlas
{
	public static final BlazeBlockTextureAtlas INSTANCE = new BlazeBlockTextureAtlas();
	
	private final BlazeTextureWrapper textureWrapper = BlazeTextureWrapper.createTextureAtlas("BlockTextureAtlas");
	
	
	
	//=============//
	// constructor //
	//=============//
	//region
	
	private BlazeBlockTextureAtlas() { }
	
	//endregion
	
	
	
	//==================//
	// texture handling //
	//==================//
	//region
	
	@Override 
	public void tryCreateOrResize(int width, int height) { this.textureWrapper.tryCreateOrResize(width, height); }
	
	public BlazeTextureWrapper getTextureWrapper() { return this.textureWrapper; }
	
	//endregion
	
	
	
	//===========//
	// uploading //
	//===========//
	//region
	
	@Override
	public void beforeWriteToTexture() { /* no setup required */ }
	
	@Override
	public void writeToTexture(ByteBuffer pixelBuffer, int destinationX, int destinationY, int tileWidth, int tileHeight)
	{
		DhBlockTextureAtlasUploadHandler.writeMipLevels(pixelBuffer, tileWidth, tileHeight, (levelData, mipLevel, size) ->
		{
			this.textureWrapper.writeToTexture(
				levelData,
				BitShiftUtil.divideByPowerOfTwo(destinationX, mipLevel), // u, halved per mip level
				BitShiftUtil.divideByPowerOfTwo(destinationY, mipLevel), // v, halved per mip level
				mipLevel,
				size, // width
				size  // height
			);
		});
	}
	
	@Override
	public void afterWriteToTexture() { /* no cleanup required */ }
	
	//endregion
	
	
	
}
#endif
