package com.seibel.distanthorizons.common.render.blaze;

#if MC_VER <= MC_26_1_2
public class BlazeOcclusionCuller {}

#else

#if MC_VER <= MC_26_2_0
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.buffers.GpuFence;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.DeviceFeatures;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderSystem;
#elif MC_VER <= MC_26_3_0
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.GpuFence;
import com.mojang.renderpearl.api.device.DeviceFeatures;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
#else
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.GpuFence;
import com.mojang.renderpearl.api.device.DeviceFeatures;
import com.mojang.renderpearl.api.device.GpuDevice;
#endif
import com.seibel.distanthorizons.common.render.blaze.util.BlazePostProcessUtil;
import com.seibel.distanthorizons.common.render.blaze.wrappers.RenderPassWrapper;
import com.seibel.distanthorizons.common.render.blaze.wrappers.RenderPipelineBuilderWrapper;
import com.seibel.distanthorizons.common.render.blaze.wrappers.texture.BlazeTextureWrapper;
import com.seibel.distanthorizons.common.render.blaze.wrappers.uniform.BlazeUniformBufferWrapper;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.BufferQuadGroup;
import com.seibel.distanthorizons.core.enums.EDhDirection;
import com.seibel.distanthorizons.core.render.renderer.AbstractOcclusionCuller;
import com.seibel.distanthorizons.coreapi.util.MathUtil;

import java.nio.ByteBuffer;

/** Skips groups of LOD quads the camera can't see. */
public class BlazeOcclusionCuller extends AbstractOcclusionCuller
{
	private static final GpuDevice GPU_DEVICE = RenderSystem.getDevice();
	private static final CommandEncoder COMMAND_ENCODER = GPU_DEVICE.createCommandEncoder();

	public static final BlazeOcclusionCuller INSTANCE = new BlazeOcclusionCuller();
	
	
	private boolean init = false;
	private RenderPipeline depthLevelPipeline;
	private GpuBuffer screenVertexBuffer;
	private RenderPipeline visibilityPipeline;
	private RenderPipeline copyCommandsPipeline;
	private final BlazeUniformBufferWrapper occlusionUniformBufferWrapper = new BlazeUniformBufferWrapper("occlusionUniformBlock");

	private GpuBuffer groupTableBuffer = null;

	/** written by the test, then by the copy pass */
	private final BlazeTextureWrapper visibleCommandTexture = BlazeTextureWrapper.createUnsignedInt("DhOcclusionVisibleCommands");
	private GpuBuffer visibleCommandBuffer = null;
	/** the taken draw lists */
	private GpuBuffer drawListCommandBuffer = null;
	private GpuBuffer drawListHiddenGroupBuffer = null;
	/** this frame's commands for the hidden groups */
	private GpuBuffer hiddenGroupCommandBuffer = null;
	private GpuBuffer commandReadBuffer = null;
	/** says when the read is done, null while none is running */
	private GpuFence commandReadFence = null;
	
	/** level 0 is DH's depth */
	private final BlazeTextureWrapper[] depthLevelTextures = new BlazeTextureWrapper[MAX_DEPTH_LEVEL_COUNT];
	private int depthLevelCount = 0;
	
	
	
	//=============//
	// constructor //
	//=============//
	//region
	
	private BlazeOcclusionCuller() { }
	
	private void tryInit()
	{
		if (this.init)
		{
			return;
		}
		this.init = true;
		
		
		
		RenderPipelineBuilderWrapper depthLevelPipelineBuilder = new RenderPipelineBuilderWrapper();
		{
			depthLevelPipelineBuilder.withFaceCulling(false);
			depthLevelPipelineBuilder.withDepthWrite(false);
			depthLevelPipelineBuilder.withDepthTest(RenderPipelineBuilderWrapper.EDhDepthTest.NONE);
			depthLevelPipelineBuilder.withoutDepthTarget();
			depthLevelPipelineBuilder.withColorWrite(true);
			depthLevelPipelineBuilder.withColorTargetFormat(GpuFormat.R32_FLOAT);
			depthLevelPipelineBuilder.withoutBlend();
			depthLevelPipelineBuilder.withPolygonMode(RenderPipelineBuilderWrapper.EDhPolygonMode.FILL);
			depthLevelPipelineBuilder.withName("occlusion_depth_level");
			
			depthLevelPipelineBuilder.withVertexShader("apply/blaze/vert");
			depthLevelPipelineBuilder.withFragmentShader("occlusion/blaze/depth_level");
			
			depthLevelPipelineBuilder.withSampler("uPreviousLevel");
			
			depthLevelPipelineBuilder.withVertexFormat(BlazePostProcessUtil.createVertexFormat());
			depthLevelPipelineBuilder.withVertexMode(RenderPipelineBuilderWrapper.EDhVertexMode.TRIANGLE_FAN);
		}
		this.depthLevelPipeline = depthLevelPipelineBuilder.build();
		
		this.screenVertexBuffer = BlazePostProcessUtil.createAndUploadScreenVertexData("DhOcclusionDepthLevel");
		
		RenderPipelineBuilderWrapper visibilityPipelineBuilder = new RenderPipelineBuilderWrapper();
		{
			visibilityPipelineBuilder.withFaceCulling(false);
			visibilityPipelineBuilder.withDepthWrite(false);
			visibilityPipelineBuilder.withDepthTest(RenderPipelineBuilderWrapper.EDhDepthTest.NONE);
			visibilityPipelineBuilder.withoutDepthTarget();
			visibilityPipelineBuilder.withColorWrite(true);
			visibilityPipelineBuilder.withColorTargetFormat(GpuFormat.R32_UINT);
			visibilityPipelineBuilder.withoutBlend();
			visibilityPipelineBuilder.withPolygonMode(RenderPipelineBuilderWrapper.EDhPolygonMode.FILL);
			visibilityPipelineBuilder.withName("occlusion_visibility");
			
			visibilityPipelineBuilder.withVertexShader("occlusion/blaze/visibility");
			visibilityPipelineBuilder.withFragmentShader("occlusion/blaze/visibility");
			
			visibilityPipelineBuilder.withTexelBuffer("uGroupTable", GpuFormat.RGBA32_SINT);
			for (int level = 0; level < MAX_DEPTH_LEVEL_COUNT; level++)
			{
				visibilityPipelineBuilder.withSampler("uDepthLevel" + level);
			}
			
			visibilityPipelineBuilder.withUniformBuffer("vertSharedUniformBlock");
			visibilityPipelineBuilder.withUniformBuffer("fragUniformBlock");
			visibilityPipelineBuilder.withUniformBuffer("occlusionUniformBlock");
			
			visibilityPipelineBuilder.withShaderDefine("TABLE_TEXELS_PER_GROUP", TABLE_TEXELS_PER_GROUP);
			visibilityPipelineBuilder.withShaderDefine("INTS_PER_COMMAND", INTS_PER_COMMAND);
			visibilityPipelineBuilder.withShaderDefine("COMMAND_TEXTURE_WIDTH", COMMAND_TEXTURE_WIDTH);
			visibilityPipelineBuilder.withShaderDefine("DOWN_QUAD_LIST", EDhDirection.DOWN.faceIndex);
			visibilityPipelineBuilder.withShaderDefine("UP_QUAD_LIST", EDhDirection.UP.faceIndex);
			visibilityPipelineBuilder.withShaderDefine("NORTH_QUAD_LIST", EDhDirection.NORTH.faceIndex);
			visibilityPipelineBuilder.withShaderDefine("SOUTH_QUAD_LIST", EDhDirection.SOUTH.faceIndex);
			visibilityPipelineBuilder.withShaderDefine("WEST_QUAD_LIST", EDhDirection.WEST.faceIndex);
			visibilityPipelineBuilder.withShaderDefine("EAST_QUAD_LIST", EDhDirection.EAST.faceIndex);
			visibilityPipelineBuilder.withShaderDefine("MODEL_QUAD_LIST", BufferQuadGroup.MODEL_QUAD_LIST_INDEX);
			
			visibilityPipelineBuilder.withVertexMode(RenderPipelineBuilderWrapper.EDhVertexMode.POINTS);
		}
		this.visibilityPipeline = visibilityPipelineBuilder.build();
		
		RenderPipelineBuilderWrapper copyCommandsPipelineBuilder = new RenderPipelineBuilderWrapper();
		{
			copyCommandsPipelineBuilder.withFaceCulling(false);
			copyCommandsPipelineBuilder.withDepthWrite(false);
			copyCommandsPipelineBuilder.withDepthTest(RenderPipelineBuilderWrapper.EDhDepthTest.NONE);
			copyCommandsPipelineBuilder.withoutDepthTarget();
			copyCommandsPipelineBuilder.withColorWrite(true);
			copyCommandsPipelineBuilder.withColorTargetFormat(GpuFormat.R32_UINT);
			copyCommandsPipelineBuilder.withoutBlend();
			copyCommandsPipelineBuilder.withPolygonMode(RenderPipelineBuilderWrapper.EDhPolygonMode.FILL);
			copyCommandsPipelineBuilder.withName("occlusion_copy_commands");
			
			copyCommandsPipelineBuilder.withVertexShader("occlusion/blaze/copy_commands");
			copyCommandsPipelineBuilder.withFragmentShader("occlusion/blaze/visibility");
			
			copyCommandsPipelineBuilder.withTexelBuffer("uHiddenGroups", GpuFormat.R32_UINT);
			copyCommandsPipelineBuilder.withTexelBuffer("uCommands", GpuFormat.R32_UINT);
			copyCommandsPipelineBuilder.withUniformBuffer("occlusionUniformBlock");
			
			copyCommandsPipelineBuilder.withShaderDefine("INTS_PER_COMMAND", INTS_PER_COMMAND);
			copyCommandsPipelineBuilder.withShaderDefine("COMMAND_TEXTURE_WIDTH", COMMAND_TEXTURE_WIDTH);
			
			copyCommandsPipelineBuilder.withVertexMode(RenderPipelineBuilderWrapper.EDhVertexMode.POINTS);
		}
		this.copyCommandsPipeline = copyCommandsPipelineBuilder.build();
		
		this.depthLevelTextures[0] = BlazeDhMetaRenderer.INSTANCE.dhDepthTextureWrapper;
		for (int level = 1; level < MAX_DEPTH_LEVEL_COUNT; level++)
		{
			this.depthLevelTextures[level] = BlazeTextureWrapper.createFloat("DhOcclusionDepthLevel" + level);
		}
	}
	
	/** remade at the new size by the next read */
	private void closeCommandRead()
	{
		if (this.commandReadBuffer != null)
		{
			this.commandReadBuffer.close();
			this.commandReadBuffer = null;
		}
		if (this.commandReadFence != null)
		{
			this.commandReadFence.close();
			this.commandReadFence = null;
		}
	}

	@Override
	protected void createGpuSlots(int slotCapacity)
	{
		if (this.groupTableBuffer != null)
		{
			this.groupTableBuffer.close();
		}
		int groupTableUsage = GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER
			| GpuBuffer.USAGE_COPY_DST;
		this.groupTableBuffer = GPU_DEVICE.createBuffer(() -> "distantHorizons:OcclusionGroupTable", groupTableUsage, (long) slotCapacity * TABLE_SLOT_BYTES);

		long commandBufferByteCount = (long) this.commandRowCount * COMMAND_TEXTURE_WIDTH * Integer.BYTES;
		this.visibleCommandTexture.tryCreateOrResize(COMMAND_TEXTURE_WIDTH, this.commandRowCount);
		int visibleCommandUsage = GpuBuffer.USAGE_INDIRECT_PARAMETERS
			| GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER
			| GpuBuffer.USAGE_COPY_DST;
		if (this.visibleCommandBuffer != null)
		{
			this.visibleCommandBuffer.close();
		}
		this.visibleCommandBuffer = GPU_DEVICE.createBuffer(() -> "distantHorizons:OcclusionVisibleCommands", visibleCommandUsage, commandBufferByteCount);
		
		if (this.drawListCommandBuffer != null)
		{
			this.drawListCommandBuffer.close();
			this.drawListHiddenGroupBuffer.close();
		}
		int drawListCommandUsage = GpuBuffer.USAGE_INDIRECT_PARAMETERS
			| GpuBuffer.USAGE_COPY_DST;
		this.drawListCommandBuffer = GPU_DEVICE.createBuffer(() -> "distantHorizons:OcclusionDrawListCommands", drawListCommandUsage, (long) slotCapacity * SLOT_COMMAND_BYTES);
		int drawListHiddenGroupUsage = GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER
			| GpuBuffer.USAGE_COPY_DST;
		this.drawListHiddenGroupBuffer = GPU_DEVICE.createBuffer(() -> "distantHorizons:OcclusionDrawListHiddenGroups", drawListHiddenGroupUsage, (long) slotCapacity * GROUPS_PER_SLOT * Integer.BYTES);
		
		if (this.hiddenGroupCommandBuffer != null)
		{
			this.hiddenGroupCommandBuffer.close();
		}
		int hiddenGroupCommandUsage = GpuBuffer.USAGE_INDIRECT_PARAMETERS
			| GpuBuffer.USAGE_COPY_DST;
		this.hiddenGroupCommandBuffer = GPU_DEVICE.createBuffer(() -> "distantHorizons:OcclusionHiddenGroupCommands", hiddenGroupCommandUsage, commandBufferByteCount);
		
		this.closeCommandRead();
	}
	
	@Override
	protected void closeGpuSlots()
	{
		this.groupTableBuffer.close();
		this.groupTableBuffer = null;

		this.visibleCommandTexture.close();
		this.visibleCommandBuffer.close();
		this.visibleCommandBuffer = null;

		this.drawListCommandBuffer.close();
		this.drawListCommandBuffer = null;
		this.drawListHiddenGroupBuffer.close();
		this.drawListHiddenGroupBuffer = null;

		this.hiddenGroupCommandBuffer.close();
		this.hiddenGroupCommandBuffer = null;

		this.closeCommandRead();
	}

	//endregion
	
	
	
	//=======//
	// slots //
	//=======//
	//region
	
	@Override
	protected void uploadGroupTable(int slot, ByteBuffer table) { COMMAND_ENCODER.writeToBuffer(this.groupTableBuffer.slice((long) slot * TABLE_SLOT_BYTES, TABLE_SLOT_BYTES), table); }

	@Override
	protected void uploadDrawLists(ByteBuffer visibleCommands, ByteBuffer hiddenGroups)
	{
		// lists can be empty
		if (visibleCommands.hasRemaining())
		{
			COMMAND_ENCODER.writeToBuffer(this.drawListCommandBuffer.slice(0, visibleCommands.remaining()), visibleCommands);
		}
		if (hiddenGroups.hasRemaining())
		{
			COMMAND_ENCODER.writeToBuffer(this.drawListHiddenGroupBuffer.slice(0, hiddenGroups.remaining()), hiddenGroups);
		}
	}

	//endregion
	
	
	
	//=========//
	// getters //
	//=========//
	//region
	
	@Override
	public boolean isSupported()
	{
		DeviceFeatures deviceFeatures = GPU_DEVICE.getDeviceInfo().features();
		return deviceFeatures.drawIndirect()
			&& deviceFeatures.multiDrawIndirect();
	}
	
	/** the groups visible at the last read */
	public GpuBufferSlice getDrawListCommands(int firstCommand, int commandCount) { return this.drawListCommandBuffer.slice((long) firstCommand * COMMAND_BYTES, (long) commandCount * COMMAND_BYTES); }
	/** this frame's commands for the groups hidden at the last read */
	public GpuBufferSlice getHiddenGroupCommands(int firstCommand, int commandCount) { return this.hiddenGroupCommandBuffer.slice((long) firstCommand * COMMAND_BYTES, (long) commandCount * COMMAND_BYTES); }
	/** the groups the test found visible this frame */
	public GpuBufferSlice getVisibleCommands(int firstCommand, int commandCount) { return this.visibleCommandBuffer.slice((long) firstCommand * COMMAND_BYTES, (long) commandCount * COMMAND_BYTES); }
	
	//endregion
	
	
	
	//======//
	// test //
	//======//
	//region
	
	private void buildDepthLevels()
	{
		int levelWidth = this.depthLevelTextures[0].getWidth();
		int levelHeight = this.depthLevelTextures[0].getHeight();
		this.depthLevelCount = 1;
		while ((levelWidth > 1 || levelHeight > 1)
			&& this.depthLevelCount < MAX_DEPTH_LEVEL_COUNT)
		{
			// rounded up for odd sizes
			levelWidth = (levelWidth + 1) / 2;
			levelHeight = (levelHeight + 1) / 2;
			
			BlazeTextureWrapper levelTexture = this.depthLevelTextures[this.depthLevelCount];
			levelTexture.tryCreateOrResize(levelWidth, levelHeight);
			try (RenderPassWrapper renderPassWrapper = new RenderPassWrapper(this::getDepthLevelPassName, levelTexture))
			{
				renderPassWrapper.bindTexture("uPreviousLevel", this.depthLevelTextures[this.depthLevelCount - 1]);
				renderPassWrapper.setVertexBuffer(this.screenVertexBuffer);
				renderPassWrapper.setPipeline(this.depthLevelPipeline);
				renderPassWrapper.draw(4);
			}
			
			this.depthLevelCount++;
		}
	}
	private String getDepthLevelPassName() { return "distantHorizons:OcclusionDepthLevel"; }
	
	/** one read at a time for the draw lists, F3 counts from it while open */
	private void tryReadCommands(int usedRowCount)
	{
		// the read finishes on a later frame
		if (this.commandReadFence != null)
		{
			if (!this.commandReadFence.awaitCompletion(/*timeout*/ 0))
			{
				return;
			}
			this.commandReadFence.close();
			this.commandReadFence = null;
			try (GpuBufferSlice.MappedView mappedView = this.commandReadBuffer.map(true, false))
			{
				this.finishRead(mappedView.data());
			}
		}

		if (this.drawListsBuilding)
		{
			return;
		}
		this.saveReadSlots();
		
		if (this.commandReadBuffer == null)
		{
			long commandBufferByteCount = (long) this.commandRowCount * COMMAND_TEXTURE_WIDTH * Integer.BYTES;
			int usage = GpuBuffer.USAGE_MAP_READ
				| GpuBuffer.USAGE_COPY_DST;
			this.commandReadBuffer = GPU_DEVICE.createBuffer(() -> "distantHorizons:OcclusionCommandRead", usage, commandBufferByteCount);
		}
		readCommands(this.visibleCommandTexture, this.commandReadBuffer, usedRowCount);
		this.commandReadFence = COMMAND_ENCODER.createFence();
	}
	
	/** call after the opaque terrain is drawn */
	public void runTest(BlazeUniformBufferWrapper vertSharedUniforms, BlazeUniformBufferWrapper fragUniforms)
	{
		this.tryInit();
		if (this.usedSlotCount == 0)
		{
			return;
		}
		
		this.buildDepthLevels();
		
		this.occlusionUniformBufferWrapper
			.putInt(this.depthLevelCount) // uDepthLevelCount
			.putInt(this.commandRowCount) // uCommandRowCount
			.finishAndUpload();
		
		try (RenderPassWrapper renderPassWrapper = new RenderPassWrapper(this::getVisibilityPassName, this.visibleCommandTexture))
		{
			renderPassWrapper.setTexelBuffer("uGroupTable", this.groupTableBuffer);
			for (int level = 0; level < MAX_DEPTH_LEVEL_COUNT; level++)
			{
				// unused levels still need a texture
				renderPassWrapper.bindTexture("uDepthLevel" + level, this.depthLevelTextures[Math.min(level, this.depthLevelCount - 1)]);
			}
			
			renderPassWrapper.setUniform("vertSharedUniformBlock", vertSharedUniforms);
			renderPassWrapper.setUniform("fragUniformBlock", fragUniforms);
			renderPassWrapper.setUniform("occlusionUniformBlock", this.occlusionUniformBufferWrapper);
			
			renderPassWrapper.setPipeline(this.visibilityPipeline);
			// one point per command int
			renderPassWrapper.draw(this.usedSlotCount * SLOT_COMMAND_INTS);
		}
		
		int usedRowCount = MathUtil.ceilDiv(this.usedSlotCount * SLOT_COMMAND_INTS, COMMAND_TEXTURE_WIDTH);
		readCommands(this.visibleCommandTexture, this.visibleCommandBuffer, usedRowCount);
		this.tryReadCommands(usedRowCount);
		
		// phase 2 draws this frame's commands for the hidden groups
		if (this.drawListHiddenGroupCount != 0)
		{
			// the test's commands were copied out already
			try (RenderPassWrapper renderPassWrapper = new RenderPassWrapper(this::getCopyCommandsPassName, this.visibleCommandTexture))
			{
				renderPassWrapper.setTexelBuffer("uHiddenGroups", this.drawListHiddenGroupBuffer);
				renderPassWrapper.setTexelBuffer("uCommands", this.visibleCommandBuffer);
				renderPassWrapper.setUniform("occlusionUniformBlock", this.occlusionUniformBufferWrapper);
				
				renderPassWrapper.setPipeline(this.copyCommandsPipeline);
				// one point per command int
				renderPassWrapper.draw(this.drawListHiddenGroupCount * INTS_PER_COMMAND);
			}
			
			int copiedRowCount = MathUtil.ceilDiv(this.drawListHiddenGroupCount * INTS_PER_COMMAND, COMMAND_TEXTURE_WIDTH);
			readCommands(this.visibleCommandTexture, this.hiddenGroupCommandBuffer, copiedRowCount);
		}
	}
	private String getVisibilityPassName() { return "distantHorizons:OcclusionVisibility"; }
	private String getCopyCommandsPassName() { return "distantHorizons:OcclusionCopyCommands"; }
	
	/** copies a command texture's rows into a buffer */
	private static void readCommands(BlazeTextureWrapper texture, GpuBuffer buffer, int rowCount)
	{
		#if MC_VER <= MC_26_3_0
		COMMAND_ENCODER.copyTextureToBuffer(texture.getTexture(), buffer, /*offset*/ 0, () -> { }, /*mipLevel*/ 0, 0, 0, COMMAND_TEXTURE_WIDTH, rowCount);
		#else
		COMMAND_ENCODER.copyTextureToBuffer(texture.getTexture(), buffer, /*offset*/ 0, /*mipLevel*/ 0, 0, 0, COMMAND_TEXTURE_WIDTH, rowCount);
		#endif
	}
	
	//endregion
	
	
	
}
#endif
