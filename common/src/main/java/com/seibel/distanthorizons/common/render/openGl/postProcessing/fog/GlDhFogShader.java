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

package com.seibel.distanthorizons.common.render.openGl.postProcessing.fog;

import com.seibel.distanthorizons.api.enums.config.EDhApiDepthDirection;
import com.seibel.distanthorizons.api.enums.config.EDhApiDepthRange;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiHeightFogDirection;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiHeightFogMixMode;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiFogRenderParam;
import com.seibel.distanthorizons.api.objects.math.DhApiMat4f;
import com.seibel.distanthorizons.common.render.openGl.GlDhMetaRenderer;
import com.seibel.distanthorizons.common.render.openGl.glObject.shader.GlShaderProgram;
import com.seibel.distanthorizons.common.render.openGl.postProcessing.GlScreenQuad;
import com.seibel.distanthorizons.common.wrappers.minecraft.MinecraftGLWrapper;
import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.common.render.openGl.util.GlAbstractShaderRenderer;
import com.seibel.distanthorizons.core.render.RenderParam;
import com.seibel.distanthorizons.core.util.LodUtil;
import com.seibel.distanthorizons.core.util.math.DhMat4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL30;

import static com.seibel.distanthorizons.lwjgl.LWJGLServiceProvider.LWJGL;

public class GlDhFogShader extends GlAbstractShaderRenderer
{
	public static final GlDhFogShader INSTANCE = new GlDhFogShader();
	
	private static final MinecraftGLWrapper GLMC = MinecraftGLWrapper.INSTANCE;
	
	
	
	public int frameBuffer;
	private DhMat4f inverseMvmProjMatrix; 
	private DhApiFogRenderParam fogRenderParams;
	
	
	
	//==========//
	// Uniforms //
	//==========//
	//region
	
	public int uDhDepthTexture;
	/** Inverted Model View Projection matrix */
	public int uInvMvmProj;
	
	public int uIsReverseZDepth;
	public int uDepthIsZeroToPositiveOne;
	
	// fog uniforms
	public int uFogDebugMode;
	
	//endregion
	
	
	
	//=============//
	// constructor //
	//=============//
	//region
	
	public GlDhFogShader() { }
	
	@Override
	public void onInit()
	{
		this.shader = new GlShaderProgram(
			"assets/distanthorizons/shaders/shared/gl/quad_apply.vert",
			"assets/distanthorizons/shaders/fog/gl/fog.frag",
			"vPosition"
		);
		
		this.uDhDepthTexture = this.shader.getUniformLocation("uDhDepthTexture");
		this.uInvMvmProj = this.shader.getUniformLocation("uInvMvmProj");
		
		this.uIsReverseZDepth = this.shader.getUniformLocation("uIsReverseZDepth");
		this.uDepthIsZeroToPositiveOne = this.shader.getUniformLocation("uDepthIsZeroToPositiveOne");
		
		// Fog uniforms
		this.uFogDebugMode = this.shader.getUniformLocation("uFogDebugMode");
			
	}
	
	//endregion
	
	
	
	//=============//
	// render prep //
	//=============//
	//region
	
	/** also used by the terrain shader for transparent LODs */
	public static void setFogUniforms(GlShaderProgram shader, RenderParam renderParams, DhApiFogRenderParam fogRenderParams)
	{
		int lodDrawDistance = Config.Client.Advanced.Graphics.Quality.lodChunkRenderDistanceRadius.get() * LodUtil.CHUNK_WIDTH;

		// Fog uniforms
		shader.setUniform(shader.getUniformLocation("uFogColor"), fogRenderParams.getFogColor());
		shader.setUniform(shader.getUniformLocation("uFogScale"), 1.f / lodDrawDistance);
		shader.setUniform(shader.getUniformLocation("uFogVerticalScale"), 1.f / renderParams.clientLevelWrapper.getMaxHeight());
		shader.setUniform(shader.getUniformLocation("uFogFalloffType"), fogRenderParams.getFarFogFalloff().value);


		// fog config
		shader.setUniform(shader.getUniformLocation("uFarFogStart"), fogRenderParams.getFarFogStartPercent());
		shader.setUniform(shader.getUniformLocation("uFarFogLength"), fogRenderParams.getFarFogEndPercent() - fogRenderParams.getFarFogStartPercent());
		shader.setUniform(shader.getUniformLocation("uFarFogMin"), fogRenderParams.getFarFogMinThickness());
		shader.setUniform(shader.getUniformLocation("uFarFogRange"), fogRenderParams.getFarFogMaxThickness() - fogRenderParams.getFarFogMinThickness());
		shader.setUniform(shader.getUniformLocation("uFarFogDensity"), fogRenderParams.getFarFogDensity());


		// height config
		EDhApiHeightFogMixMode heightFogMixingMode = fogRenderParams.getHeightFogMixingMode();
		boolean heightFogEnabled = 
			heightFogMixingMode != EDhApiHeightFogMixMode.SPHERICAL 
			&& heightFogMixingMode != EDhApiHeightFogMixMode.CYLINDRICAL;
		boolean useSphericalFog = heightFogMixingMode == EDhApiHeightFogMixMode.SPHERICAL;
		EDhApiHeightFogDirection heightFogDirection = fogRenderParams.getHeightFogDirection();

		shader.setUniform(shader.getUniformLocation("uHeightFogStart"), fogRenderParams.getHeightFogStartPercent());
		shader.setUniform(shader.getUniformLocation("uHeightFogLength"), fogRenderParams.getHeightFogEndPercent() - fogRenderParams.getHeightFogStartPercent());
		shader.setUniform(shader.getUniformLocation("uHeightFogMin"), fogRenderParams.getFarFogMinThickness());
		shader.setUniform(shader.getUniformLocation("uHeightFogRange"), fogRenderParams.getFarFogMaxThickness() - fogRenderParams.getFarFogMinThickness());
		shader.setUniform(shader.getUniformLocation("uHeightFogDensity"), fogRenderParams.getFarFogDensity());


		shader.setUniform(shader.getUniformLocation("uHeightFogEnabled"), heightFogEnabled);
		shader.setUniform(shader.getUniformLocation("uHeightFogFalloffType"), fogRenderParams.getHeightFogFalloff().value);
		shader.setUniform(shader.getUniformLocation("uHeightFogBaseHeight"), fogRenderParams.getHeightFogBaseHeight());
		shader.setUniform(shader.getUniformLocation("uHeightBasedOnCamera"), heightFogDirection.basedOnCamera);
		shader.setUniform(shader.getUniformLocation("uHeightFogAppliesUp"), heightFogDirection.fogAppliesUp);
		shader.setUniform(shader.getUniformLocation("uHeightFogAppliesDown"), heightFogDirection.fogAppliesDown);
		shader.setUniform(shader.getUniformLocation("uUseSphericalFog"), useSphericalFog);
		shader.setUniform(shader.getUniformLocation("uHeightFogMixingMode"), heightFogMixingMode.value);
		shader.setUniform(shader.getUniformLocation("uCameraBlockYPos"), (float)renderParams.exactCameraPosition.y);
	}

	@Override
	protected void onApplyUniforms(RenderParam renderParams)
	{
		this.shader.setUniform(this.uInvMvmProj, this.inverseMvmProjMatrix);
		
		this.shader.setUniform(this.uIsReverseZDepth, (renderParams.renderDefinition.getDepthDirection() == EDhApiDepthDirection.REVERSE_Z) ? 1 : 0);
		this.shader.setUniform(this.uDepthIsZeroToPositiveOne, (renderParams.renderDefinition.getDepthRange() == EDhApiDepthRange.ZERO_TO_POS_ONE) ? 1 : 0);
		
		
		this.shader.setUniform(this.uFogDebugMode, 0); // 0 = normal // 1 = render everything with fog color // 7 = use debug rendering
		setFogUniforms(this.shader, renderParams, this.fogRenderParams);
		
	}
	
	public void prepUniformObjects(DhApiMat4f modelViewProjectionMatrix, DhApiFogRenderParam fogRenderParams)
	{
		this.inverseMvmProjMatrix = new DhMat4f(modelViewProjectionMatrix);
		this.inverseMvmProjMatrix.invert();
		
		this.fogRenderParams = fogRenderParams;
	}
	
	//endregion
	
	
	
	//========//
	// render //
	//========//
	//region
	
	@Override
	protected void onRender(RenderParam renderParams)
	{
		GLMC.glBindFramebuffer(GL30.GL_FRAMEBUFFER, this.frameBuffer);
		GLMC.disableScissorTest();
		GLMC.disableDepthTest();
		GLMC.disableBlend();
		
		GLMC.glActiveTexture(GL13.GL_TEXTURE0);
		GLMC.glBindTexture(GlDhMetaRenderer.INSTANCE.getActiveDepthTextureId());
		LWJGL.glUniform1i(this.uDhDepthTexture, 0);
		
		// this is necessary for MC 1.16 (IE Legacy OpenGL)
		// otherwise the framebuffer isn't cleared correctly and the fog smears across the screen
		if (MC_RENDER.runningLegacyOpenGL())
		{
			// in another part of the DH code we set the fog color to opaque, here it needs to be transparent
			float[] clearColorValues = new float[4];
			LWJGL.glGetFloatv(GL11.GL_COLOR_CLEAR_VALUE, clearColorValues);
			LWJGL.glClearColor(clearColorValues[0], clearColorValues[1], clearColorValues[2], 0.0f);
			
			LWJGL.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
		}
		
		
		GlScreenQuad.INSTANCE.render();
	}
	
	//endregion
	
	
}
