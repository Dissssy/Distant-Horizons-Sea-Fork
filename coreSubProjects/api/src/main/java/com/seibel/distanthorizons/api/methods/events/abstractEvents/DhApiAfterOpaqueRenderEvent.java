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

package com.seibel.distanthorizons.api.methods.events.abstractEvents;

import com.seibel.distanthorizons.api.methods.events.interfaces.IDhApiEvent;
import com.seibel.distanthorizons.api.methods.events.interfaces.IDhApiEventParam;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiEventParam;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiFogRenderParam;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;

/**
 * Fired once per frame after Distant Horizons has drawn its opaque LODs,
 * SSAO and custom objects, and before it draws transparent LODs and its fog. <br><br>
 * 
 * While this event fires DH's framebuffer is bound, so anything drawn here
 * lands in DH's color and depth textures. DH's fog is a post-process pass that
 * reads DH's depth texture after this event, so geometry drawn here that writes
 * depth is fogged by DH exactly like its LODs. <br><br>
 * 
 * Listeners must leave DH's framebuffer bound and restore any other OpenGL
 * state they change (program, VAO, blend, depth test/func/mask, culling, viewport). <br><br>
 * 
 * The framebuffer and texture names are OpenGL names and are -1 when another
 * rendering engine (Blaze3D) is in use. <br><br>
 * 
 * Not fired on the deferred (shader pack) transparent pass.
 * 
 * @since API 7.4.0
 */
public abstract class DhApiAfterOpaqueRenderEvent implements IDhApiEvent<DhApiAfterOpaqueRenderEvent.EventParam>
{
	/** Fired after the opaque LOD passes, before transparent LODs and fog. */
	public abstract void afterOpaqueRender(DhApiEventParam<EventParam> event);
	
	
	//=========================//
	// internal DH API methods //
	//=========================//
	
	@Override
	public final void fireEvent(DhApiEventParam<EventParam> event) { this.afterOpaqueRender(event); }
	
	
	
	//==================//
	// parameter object //
	//==================//
	
	public static class EventParam implements IDhApiEventParam
	{
		private DhApiRenderParam renderParam;
		private DhApiFogRenderParam fogRenderParam;
		private boolean fogEnabled;
		private float fogDistanceInBlocks;
		private int framebufferGlId;
		private int colorTextureGlId;
		private int depthTextureGlId;
		private int waterDepthTextureGlId;
		
		
		
		public EventParam() {}
		
		public void update(
				DhApiRenderParam renderParam, 
				DhApiFogRenderParam fogRenderParam, boolean fogEnabled, float fogDistanceInBlocks,
				int framebufferGlId, int colorTextureGlId, int depthTextureGlId, int waterDepthTextureGlId)
		{
			this.renderParam = renderParam;
			this.fogRenderParam = fogRenderParam;
			this.fogEnabled = fogEnabled;
			this.fogDistanceInBlocks = fogDistanceInBlocks;
			this.framebufferGlId = framebufferGlId;
			this.colorTextureGlId = colorTextureGlId;
			this.depthTextureGlId = depthTextureGlId;
			this.waterDepthTextureGlId = waterDepthTextureGlId;
		}
		
		
		
		//=========//
		// getters //
		//=========//
		
		/** 
		 * DH's projection and model view matrices, near and far clip planes and render definition
		 * (whose depth direction and range say how DH's depth texture is laid out). 
		 */
		public DhApiRenderParam getRenderParam() { return this.renderParam; }
		
		/** 
		 * The fog DH computed for this frame before {@link DhApiBeforeFogRenderEvent} listeners changed it. 
		 * Start and end values are fractions of {@link #getFogDistanceInBlocks()}.
		 */
		public DhApiFogRenderParam getFogRenderParam() { return this.fogRenderParam; }
		/** false if DH's fog pass is turned off this frame (it can still be cancelled by {@link DhApiBeforeFogRenderEvent}) */
		public boolean isFogEnabled() { return this.fogEnabled; }
		/** The distance, in blocks, that DH's fog start and end fractions are relative to (the LOD render distance). */
		public float getFogDistanceInBlocks() { return this.fogDistanceInBlocks; }
		
		/** OpenGL name of the framebuffer DH is drawing into, currently bound. -1 if not using OpenGL. */
		public int getFramebufferGlId() { return this.framebufferGlId; }
		/** OpenGL name of DH's color texture. -1 if not using OpenGL. */
		public int getColorTextureGlId() { return this.colorTextureGlId; }
		/** OpenGL name of DH's depth texture. -1 if not using OpenGL. */
		public int getDepthTextureGlId() { return this.depthTextureGlId; }
		/**
		 * OpenGL name of the water depth texture, or -1 when 
		 * {@link com.seibel.distanthorizons.api.interfaces.config.client.IDhApiGraphicsConfig#waterDepthMask()} is off
		 * or isn't supported by the active renderer. <br><br>
		 * 
		 * The same size, format and depth convention as {@link #getDepthTextureGlId()}. 
		 * Each frame it is cleared to the far depth ("no water") and then holds the depth of the nearest 
		 * LOD water surface at every pixel where that water is in front of everything in DH's depth texture.
		 */
		public int getWaterDepthTextureGlId() { return this.waterDepthTextureGlId; }
		
		
		
		//==========================//
		// base api event overrides //
		//==========================//
		
		/** fired every frame, so the same instance is reused instead of copied */
		@Override
		public EventParam copy() { return this; }
		
		@Override
		public boolean getCopyBeforeFire() { return false; }
		
	}
	
}
