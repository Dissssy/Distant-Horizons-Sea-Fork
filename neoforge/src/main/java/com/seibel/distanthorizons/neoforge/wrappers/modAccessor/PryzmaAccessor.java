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

package com.seibel.distanthorizons.neoforge.wrappers.modAccessor;

#if MC_VER >= MC_1_20_6

import com.seibel.distanthorizons.core.logging.DhLogger;
import com.seibel.distanthorizons.core.logging.DhLoggerBuilder;
import com.seibel.distanthorizons.core.wrapperInterfaces.modAccessor.IIrisAccessor;

import java.lang.reflect.Method;

public class PryzmaAccessor implements IIrisAccessor
{
	private static final DhLogger LOGGER = new DhLoggerBuilder().build();
	private static final String SHADER_API_CLASS = "net.pryzma.shader.api.v0.ShaderApi";
	
	private final Object apiInstance;
	private final Method isShaderPackInUseMethod;
	private final Method isRenderingShadowPassMethod;
	private final Method isReverseZDuringShadersMethod;
	private final Method supportsMultiBackendMethod;
	
	
	
	public PryzmaAccessor()
	{
		Object instance = null;
		Method shaderPackInUse = null;
		Method renderingShadowPass = null;
		Method reverseZDuringShaders = null;
		Method multiBackend = null;
		
		try
		{
			Class<?> apiClass = Class.forName(SHADER_API_CLASS);
			instance = apiClass.getMethod("getInstance").invoke(null);
			shaderPackInUse = apiClass.getMethod("isShaderPackInUse");
			renderingShadowPass = apiClass.getMethod("isRenderingShadowPass");
			reverseZDuringShaders = getOptionalMethod(apiClass, "isReverseZDuringShaders");
			multiBackend = getOptionalMethod(apiClass, "supportsMultiBackend");
		}
		catch (ReflectiveOperationException e)
		{
			LOGGER.warn("Failed to bind Pryzma ShaderApi, shader detection will be disabled.", e);
		}
		
		this.apiInstance = instance;
		this.isShaderPackInUseMethod = shaderPackInUse;
		this.isRenderingShadowPassMethod = renderingShadowPass;
		this.isReverseZDuringShadersMethod = reverseZDuringShaders;
		this.supportsMultiBackendMethod = multiBackend;
	}
	
	
	
	@Override
	public String getModName() { return "pryzma"; }
	
	@Override
	public boolean isShaderPackInUse() { return this.invokeBoolean(this.isShaderPackInUseMethod, false); }
	
	@Override
	public boolean isRenderingShadowPass() { return this.invokeBoolean(this.isRenderingShadowPassMethod, false); }
	
	@Override
	public boolean isReverseZDuringShaders()
	{
		#if MC_VER <= MC_1_21_11
		return false;
		#else
		return this.invokeBoolean(this.isReverseZDuringShadersMethod, true);
		#endif
	}
	
	@Override
	public int getFramebufferDepthTextureId(Object framebuffer)
	{
		return -1;
	}
	
	@Override
	public boolean supportsMultiBackend()
	{
		#if MC_VER <= MC_26_2_0
		return false;
		#else
		return this.invokeBoolean(this.supportsMultiBackendMethod, false);
		#endif
	}
	
	
	
	private boolean invokeBoolean(Method method, boolean fallback)
	{
		if (this.apiInstance == null || method == null)
		{
			return fallback;
		}
		
		try
		{
			return Boolean.TRUE.equals(method.invoke(this.apiInstance));
		}
		catch (ReflectiveOperationException e)
		{
			return fallback;
		}
	}
	
	private static Method getOptionalMethod(Class<?> apiClass, String methodName)
	{
		try
		{
			return apiClass.getMethod(methodName);
		}
		catch (NoSuchMethodException e)
		{
			return null;
		}
	}
	
}

#endif
