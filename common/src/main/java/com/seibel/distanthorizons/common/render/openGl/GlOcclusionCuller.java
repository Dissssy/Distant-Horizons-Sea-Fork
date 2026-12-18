package com.seibel.distanthorizons.common.render.openGl;

import com.seibel.distanthorizons.api.enums.config.EDhApiDepthRange;
import com.seibel.distanthorizons.api.objects.math.DhApiVec3i;
import com.seibel.distanthorizons.common.render.openGl.glObject.GLProxy;
import com.seibel.distanthorizons.common.render.openGl.glObject.GLState;
import com.seibel.distanthorizons.common.render.openGl.glObject.GlDhFramebuffer;
import com.seibel.distanthorizons.common.render.openGl.glObject.shader.GlShaderProgram;
import com.seibel.distanthorizons.common.render.openGl.glObject.texture.EGlDhInternalTextureFormat;
import com.seibel.distanthorizons.common.render.openGl.glObject.texture.EGlDhPixelFormat;
import com.seibel.distanthorizons.common.render.openGl.glObject.texture.EGlDhPixelType;
import com.seibel.distanthorizons.common.render.openGl.glObject.texture.GlDhColorTexture;
import com.seibel.distanthorizons.common.render.openGl.glObject.vertexAttribute.GlAbstractVertexAttribute;
import com.seibel.distanthorizons.common.render.openGl.postProcessing.GlScreenQuad;
import com.seibel.distanthorizons.common.wrappers.minecraft.MinecraftGLWrapper;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.BufferQuadGroup;
import com.seibel.distanthorizons.core.dependencyInjection.SingletonInjector;
import com.seibel.distanthorizons.core.enums.EDhDirection;
import com.seibel.distanthorizons.core.render.RenderParam;
import com.seibel.distanthorizons.core.render.renderer.AbstractOcclusionCuller;
import com.seibel.distanthorizons.core.util.math.DhVec3d;
import com.seibel.distanthorizons.core.util.math.DhVec3f;
import com.seibel.distanthorizons.core.wrapperInterfaces.minecraft.IMinecraftRenderWrapper;
import com.seibel.distanthorizons.coreapi.util.MathUtil;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL32;

import java.nio.ByteBuffer;

import static com.seibel.distanthorizons.lwjgl.LWJGLServiceProvider.LWJGL;

/** Skips groups of LOD quads the camera can't see. */
public class GlOcclusionCuller extends AbstractOcclusionCuller
{
	private static final MinecraftGLWrapper GLMC = MinecraftGLWrapper.INSTANCE;
	private static final IMinecraftRenderWrapper MC_RENDER = SingletonInjector.INSTANCE.get(IMinecraftRenderWrapper.class);

	public static final GlOcclusionCuller INSTANCE = new GlOcclusionCuller();

	/** above the units MC's state manager tracks */
	private static final int FIRST_TEXTURE_UNIT = 12;
	private static final int FIRST_DEPTH_LEVEL_TEXTURE_UNIT = FIRST_TEXTURE_UNIT + 1;


	private boolean init = false;
	private GlShaderProgram depthLevelProgram;
	private GlShaderProgram visibilityProgram;
	private GlShaderProgram copyCommandsProgram;
	/** the test draws points without vertex data */
	private GlAbstractVertexAttribute emptyVao;
	private GlDhFramebuffer depthLevelFramebuffer;
	private GlDhFramebuffer commandFramebuffer;

	private int uWorldYOffset;
	private int uEarthRadius;
	private int uCorseCameraPos;
	private int uFineCameraPos;
	private int uCombinedMatrix;
	private int uClipDistance;
	private int uDepthLevelCount;
	private int uCommandRowCount;
	private int uDepthIsZeroToPositiveOne;
	private int uCopyCommandRowCount;

	private int groupTableBuffer = 0;
	private int groupTableTexture;

	/** written by the test, then by the copy pass */
	private GlDhColorTexture visibleCommandTexture = null;
	private int visibleCommandBuffer = 0;
	/** the taken draw lists */
	private int drawListCommandBuffer = 0;
	private int drawListHiddenGroupBuffer = 0;
	/** this frame's commands for the hidden groups */
	private int hiddenGroupCommandBuffer = 0;
	/** the copy pass reads these buffers */
	private int hiddenGroupsTexture;
	private int commandsTexture;

	private int commandReadBuffer = 0;
	private long commandReadByteCount = 0;
	/** says when the read is done, 0 while none is running */
	private long commandReadFence = 0;

	/** level 0 is DH's depth */
	private final int[] depthLevelTextureIds = new int[MAX_DEPTH_LEVEL_COUNT];
	private final GlDhColorTexture[] depthLevelTextures = new GlDhColorTexture[MAX_DEPTH_LEVEL_COUNT];
	private int depthLevelCount = 0;



	//=============//
	// constructor //
	//=============//
	//region

	private GlOcclusionCuller() { }

	private void tryInit()
	{
		if (this.init)
		{
			return;
		}
		this.init = true;



		this.depthLevelProgram = new GlShaderProgram(
			"assets/distanthorizons/shaders/shared/gl/quad_apply.vert",
			"assets/distanthorizons/shaders/occlusion/gl/depth_level.frag",
			"vPosition");
		this.depthLevelProgram.setUniform(this.depthLevelProgram.getUniformLocation("uPreviousLevel"), FIRST_TEXTURE_UNIT);

		String defines = ""
			+ "#define TABLE_TEXELS_PER_GROUP " + TABLE_TEXELS_PER_GROUP + "\n"
			+ "#define INTS_PER_COMMAND " + INTS_PER_COMMAND + "\n"
			+ "#define COMMAND_TEXTURE_WIDTH " + COMMAND_TEXTURE_WIDTH + "\n"
			+ "#define DOWN_QUAD_LIST " + EDhDirection.DOWN.faceIndex + "\n"
			+ "#define UP_QUAD_LIST " + EDhDirection.UP.faceIndex + "\n"
			+ "#define NORTH_QUAD_LIST " + EDhDirection.NORTH.faceIndex + "\n"
			+ "#define SOUTH_QUAD_LIST " + EDhDirection.SOUTH.faceIndex + "\n"
			+ "#define WEST_QUAD_LIST " + EDhDirection.WEST.faceIndex + "\n"
			+ "#define EAST_QUAD_LIST " + EDhDirection.EAST.faceIndex + "\n"
			+ "#define MODEL_QUAD_LIST " + BufferQuadGroup.MODEL_QUAD_LIST_INDEX + "\n";
		this.visibilityProgram = new GlShaderProgram(
			"assets/distanthorizons/shaders/occlusion/gl/visibility.vert",
			"assets/distanthorizons/shaders/occlusion/gl/visibility.frag",
			new String[0], defines);

		this.uWorldYOffset = this.visibilityProgram.getUniformLocation("uWorldYOffset");
		this.uEarthRadius = this.visibilityProgram.getUniformLocation("uEarthRadius");
		this.uCorseCameraPos = this.visibilityProgram.getUniformLocation("uCorseCameraPos");
		this.uFineCameraPos = this.visibilityProgram.getUniformLocation("uFineCameraPos");
		this.uCombinedMatrix = this.visibilityProgram.getUniformLocation("uCombinedMatrix");
		this.uClipDistance = this.visibilityProgram.getUniformLocation("uClipDistance");
		this.uDepthLevelCount = this.visibilityProgram.getUniformLocation("uDepthLevelCount");
		this.uCommandRowCount = this.visibilityProgram.getUniformLocation("uCommandRowCount");
		this.uDepthIsZeroToPositiveOne = this.visibilityProgram.getUniformLocation("uDepthIsZeroToPositiveOne");

		this.visibilityProgram.setUniform(this.visibilityProgram.getUniformLocation("uGroupTable"), FIRST_TEXTURE_UNIT);
		for (int level = 0; level < MAX_DEPTH_LEVEL_COUNT; level++)
		{
			this.visibilityProgram.setUniform(this.visibilityProgram.getUniformLocation("uDepthLevel" + level), FIRST_DEPTH_LEVEL_TEXTURE_UNIT + level);
		}

		this.copyCommandsProgram = new GlShaderProgram(
			"assets/distanthorizons/shaders/occlusion/gl/copy_commands.vert",
			"assets/distanthorizons/shaders/occlusion/gl/visibility.frag",
			new String[0], defines);
		this.uCopyCommandRowCount = this.copyCommandsProgram.getUniformLocation("uCommandRowCount");
		this.copyCommandsProgram.setUniform(this.copyCommandsProgram.getUniformLocation("uHiddenGroups"), FIRST_TEXTURE_UNIT);
		this.copyCommandsProgram.setUniform(this.copyCommandsProgram.getUniformLocation("uCommands"), FIRST_TEXTURE_UNIT + 1);

		this.emptyVao = GlAbstractVertexAttribute.create();
		this.depthLevelFramebuffer = new GlDhFramebuffer();
		this.commandFramebuffer = new GlDhFramebuffer();
		this.groupTableTexture = GLMC.glGenTextures();
		this.hiddenGroupsTexture = GLMC.glGenTextures();
		this.commandsTexture = GLMC.glGenTextures();

		for (int level = 1; level < MAX_DEPTH_LEVEL_COUNT; level++)
		{
			this.depthLevelTextures[level] = GlDhColorTexture.builder()
				.setDimensions(1, 1)
				.setInternalFormat(EGlDhInternalTextureFormat.R32F)
				.setPixelFormat(EGlDhPixelFormat.RED)
				.setPixelType(EGlDhPixelType.FLOAT)
				.build();
		}
	}

	/** makes the buffer the first time */
	private static int resizeBuffer(int buffer, long byteCount)
	{
		if (buffer == 0)
		{
			buffer = GLMC.glGenBuffers();
		}
		LWJGL.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, buffer);
		LWJGL.glBufferData(GL31.GL_COPY_WRITE_BUFFER, byteCount, GL15.GL_DYNAMIC_DRAW);
		return buffer;
	}

	/** makes the texture the first time */
	private static GlDhColorTexture resizeCommandTexture(GlDhColorTexture texture, int rowCount)
	{
		if (texture == null)
		{
			return GlDhColorTexture.builder()
				.setDimensions(COMMAND_TEXTURE_WIDTH, rowCount)
				.setInternalFormat(EGlDhInternalTextureFormat.R32UI)
				.setPixelFormat(EGlDhPixelFormat.RED_INTEGER)
				.setPixelType(EGlDhPixelType.UNSIGNED_INT)
				.build();
		}
		texture.resize(COMMAND_TEXTURE_WIDTH, rowCount);
		return texture;
	}

	@Override
	protected void createGpuSlots(int slotCapacity)
	{
		// making textures changes the bound texture
		try (GLState state = new GLState())
		{
			this.groupTableBuffer = resizeBuffer(this.groupTableBuffer, (long) slotCapacity * TABLE_SLOT_BYTES);

			long commandBufferByteCount = (long) this.commandRowCount * COMMAND_TEXTURE_WIDTH * Integer.BYTES;
			this.visibleCommandTexture = resizeCommandTexture(this.visibleCommandTexture, this.commandRowCount);
			this.visibleCommandBuffer = resizeBuffer(this.visibleCommandBuffer, commandBufferByteCount);

			this.drawListCommandBuffer = resizeBuffer(this.drawListCommandBuffer, (long) slotCapacity * SLOT_COMMAND_BYTES);
			this.drawListHiddenGroupBuffer = resizeBuffer(this.drawListHiddenGroupBuffer, (long) slotCapacity * GROUPS_PER_SLOT * Integer.BYTES);
			this.hiddenGroupCommandBuffer = resizeBuffer(this.hiddenGroupCommandBuffer, commandBufferByteCount);
		}

		// the slots it would read are gone
		if (this.commandReadFence != 0)
		{
			LWJGL.glDeleteSync(this.commandReadFence);
			this.commandReadFence = 0;
		}
	}

	@Override
	protected void closeGpuSlots()
	{
		GLMC.glDeleteBuffers(this.groupTableBuffer);
		this.groupTableBuffer = 0;

		this.visibleCommandTexture.destroy();
		this.visibleCommandTexture = null;
		GLMC.glDeleteBuffers(this.visibleCommandBuffer);
		this.visibleCommandBuffer = 0;

		GLMC.glDeleteBuffers(this.drawListCommandBuffer);
		this.drawListCommandBuffer = 0;
		GLMC.glDeleteBuffers(this.drawListHiddenGroupBuffer);
		this.drawListHiddenGroupBuffer = 0;
		GLMC.glDeleteBuffers(this.hiddenGroupCommandBuffer);
		this.hiddenGroupCommandBuffer = 0;

		if (this.commandReadBuffer != 0)
		{
			GLMC.glDeleteBuffers(this.commandReadBuffer);
			this.commandReadBuffer = 0;
		}
		if (this.commandReadFence != 0)
		{
			LWJGL.glDeleteSync(this.commandReadFence);
			this.commandReadFence = 0;
		}
	}

	//endregion



	//=======//
	// slots //
	//=======//
	//region

	@Override
	protected void uploadGroupTable(int slot, ByteBuffer table)
	{
		LWJGL.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, this.groupTableBuffer);
		LWJGL.glBufferSubData(GL31.GL_COPY_WRITE_BUFFER, (long) slot * TABLE_SLOT_BYTES, table);
	}

	@Override
	protected void uploadDrawLists(ByteBuffer visibleCommands, ByteBuffer hiddenGroups)
	{
		LWJGL.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, this.drawListCommandBuffer);
		LWJGL.glBufferSubData(GL31.GL_COPY_WRITE_BUFFER, 0, visibleCommands);
		LWJGL.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, this.drawListHiddenGroupBuffer);
		LWJGL.glBufferSubData(GL31.GL_COPY_WRITE_BUFFER, 0, hiddenGroups);
	}

	//endregion



	//=========//
	// getters //
	//=========//
	//region

	@Override
	public boolean isSupported() { return GLProxy.getInstance().multiDrawIndirectSupported; }

	/** the groups visible at the last read */
	public int getDrawListCommands() { return this.drawListCommandBuffer; }
	/** this frame's commands for the groups hidden at the last read */
	public int getHiddenGroupCommands() { return this.hiddenGroupCommandBuffer; }
	/** the groups the test found visible this frame */
	public int getVisibleCommands() { return this.visibleCommandBuffer; }


	//endregion



	//======//
	// test //
	//======//
	//region

	private void buildDepthLevels()
	{
		int levelWidth = MC_RENDER.getTargetFramebufferViewportWidth();
		int levelHeight = MC_RENDER.getTargetFramebufferViewportHeight();
		this.depthLevelTextureIds[0] = GlDhMetaRenderer.INSTANCE.getActiveDepthTextureId();
		this.depthLevelCount = 1;

		this.depthLevelProgram.bind();
		LWJGL.glActiveTexture(GL13.GL_TEXTURE0 + FIRST_TEXTURE_UNIT);
		while ((levelWidth > 1 || levelHeight > 1)
			&& this.depthLevelCount < MAX_DEPTH_LEVEL_COUNT)
		{
			// rounded up for odd sizes
			levelWidth = (levelWidth + 1) / 2;
			levelHeight = (levelHeight + 1) / 2;

			GlDhColorTexture levelTexture = this.depthLevelTextures[this.depthLevelCount];
			if (levelTexture.getWidth() != levelWidth
				|| levelTexture.getHeight() != levelHeight)
			{
				levelTexture.resize(levelWidth, levelHeight);
			}
			this.depthLevelTextureIds[this.depthLevelCount] = levelTexture.getTextureId();

			this.depthLevelFramebuffer.addColorAttachment(0, levelTexture.getTextureId());
			GLMC.glViewport(0, 0, levelWidth, levelHeight);
			LWJGL.glBindTexture(GL11.GL_TEXTURE_2D, this.depthLevelTextureIds[this.depthLevelCount - 1]);
			GlScreenQuad.INSTANCE.render();

			this.depthLevelCount++;
		}
	}

	/** reads the test's texture into a buffer */
	private void readCommands(int buffer, int usedRowCount)
	{
		LWJGL.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, buffer);
		LWJGL.glReadPixels(0, 0, COMMAND_TEXTURE_WIDTH, usedRowCount, GL30.GL_RED_INTEGER, GL11.GL_UNSIGNED_INT, 0);
	}

	/** one read at a time for the draw lists, F3 counts from it while open */
	private void tryReadCommands(int usedRowCount)
	{
		// the read finishes on a later frame
		if (this.commandReadFence != 0)
		{
			int fenceStatus = LWJGL.glClientWaitSync(this.commandReadFence, /*flags*/ 0, /*timeoutInNs*/ 0);
			if (fenceStatus != GL32.GL_ALREADY_SIGNALED
				&& fenceStatus != GL32.GL_CONDITION_SATISFIED)
			{
				return;
			}
			LWJGL.glDeleteSync(this.commandReadFence);
			this.commandReadFence = 0;

			LWJGL.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, this.commandReadBuffer);
			ByteBuffer commands = LWJGL.glMapBufferRange(GL21.GL_PIXEL_PACK_BUFFER, 0, this.commandReadByteCount, GL30.GL_MAP_READ_BIT);
			this.finishRead(commands);
			LWJGL.glUnmapBuffer(GL21.GL_PIXEL_PACK_BUFFER);
		}

		if (this.drawListsBuilding)
		{
			return;
		}
		this.saveReadSlots();

		if (this.commandReadBuffer == 0)
		{
			this.commandReadBuffer = GLMC.glGenBuffers();
		}
		this.commandReadByteCount = (long) usedRowCount * COMMAND_TEXTURE_WIDTH * Integer.BYTES;
		LWJGL.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, this.commandReadBuffer);
		LWJGL.glBufferData(GL21.GL_PIXEL_PACK_BUFFER, this.commandReadByteCount, GL15.GL_STREAM_READ);
		this.readCommands(this.commandReadBuffer, usedRowCount);
		this.commandReadFence = LWJGL.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
	}

	/** call after the opaque terrain is drawn */
	public void runTest(RenderParam renderParam, float earthRadiusInBlocks, float clipDistanceInBlocks)
	{
		try (GLState state = new GLState())
		{
			this.tryInit();
			if (this.usedSlotCount == 0)
			{
				return;
			}

			this.buildDepthLevels();

			this.commandFramebuffer.addColorAttachment(0, this.visibleCommandTexture.getTextureId());
			GLMC.glViewport(0, 0, COMMAND_TEXTURE_WIDTH, this.commandRowCount);

			this.visibilityProgram.bind();
			DhVec3d cameraPos = renderParam.exactCameraPosition;
			int camFloorX = (int) Math.floor(cameraPos.x);
			int camFloorY = (int) Math.floor(cameraPos.y);
			int camFloorZ = (int) Math.floor(cameraPos.z);
			this.visibilityProgram.setUniform(this.uCorseCameraPos, new DhApiVec3i(camFloorX, camFloorY, camFloorZ));
			DhVec3f fineCameraPos = new DhVec3f(
				(float) (cameraPos.x - camFloorX),
				(float) (cameraPos.y - camFloorY),
				(float) (cameraPos.z - camFloorZ));
			this.visibilityProgram.setUniform(this.uFineCameraPos, fineCameraPos);
			this.visibilityProgram.setUniform(this.uCombinedMatrix, renderParam.dhMvmProjMatrix);
			this.visibilityProgram.setUniform(this.uWorldYOffset, (float) renderParam.worldYOffset);
			this.visibilityProgram.setUniform(this.uEarthRadius, earthRadiusInBlocks);
			this.visibilityProgram.setUniform(this.uClipDistance, clipDistanceInBlocks);
			this.visibilityProgram.setUniform(this.uDepthLevelCount, this.depthLevelCount);
			this.visibilityProgram.setUniform(this.uCommandRowCount, this.commandRowCount);
			this.visibilityProgram.setUniform(this.uDepthIsZeroToPositiveOne, (renderParam.renderDefinition.getDepthRange() == EDhApiDepthRange.ZERO_TO_POS_ONE));

			LWJGL.glActiveTexture(GL13.GL_TEXTURE0 + FIRST_TEXTURE_UNIT);
			LWJGL.glBindTexture(GL31.GL_TEXTURE_BUFFER, this.groupTableTexture);
			LWJGL.glTexBuffer(GL31.GL_TEXTURE_BUFFER, GL30.GL_RGBA32I, this.groupTableBuffer);
			for (int level = 0; level < MAX_DEPTH_LEVEL_COUNT; level++)
			{
				// unused levels still need a texture
				LWJGL.glActiveTexture(GL13.GL_TEXTURE0 + FIRST_DEPTH_LEVEL_TEXTURE_UNIT + level);
				LWJGL.glBindTexture(GL11.GL_TEXTURE_2D, this.depthLevelTextureIds[Math.min(level, this.depthLevelCount - 1)]);
			}

			this.emptyVao.bind();
			// one point per command int
			LWJGL.glDrawArrays(GL11.GL_POINTS, 0, this.usedSlotCount * SLOT_COMMAND_INTS);

			// others can leave these changed
			LWJGL.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 4);
			LWJGL.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, 0);

			int usedRowCount = MathUtil.ceilDiv(this.usedSlotCount * SLOT_COMMAND_INTS, COMMAND_TEXTURE_WIDTH);
			this.readCommands(this.visibleCommandBuffer, usedRowCount);
			this.tryReadCommands(usedRowCount);

			// phase 2 draws this frame's commands for the hidden groups
			if (this.drawListHiddenGroupCount != 0)
			{
				// the test's commands were copied out already
				this.copyCommandsProgram.bind();
				this.copyCommandsProgram.setUniform(this.uCopyCommandRowCount, this.commandRowCount);
				LWJGL.glActiveTexture(GL13.GL_TEXTURE0 + FIRST_TEXTURE_UNIT);
				LWJGL.glBindTexture(GL31.GL_TEXTURE_BUFFER, this.hiddenGroupsTexture);
				LWJGL.glTexBuffer(GL31.GL_TEXTURE_BUFFER, GL30.GL_R32UI, this.drawListHiddenGroupBuffer);
				LWJGL.glActiveTexture(GL13.GL_TEXTURE0 + FIRST_TEXTURE_UNIT + 1);
				LWJGL.glBindTexture(GL31.GL_TEXTURE_BUFFER, this.commandsTexture);
				LWJGL.glTexBuffer(GL31.GL_TEXTURE_BUFFER, GL30.GL_R32UI, this.visibleCommandBuffer);
				// one point per command int
				LWJGL.glDrawArrays(GL11.GL_POINTS, 0, this.drawListHiddenGroupCount * INTS_PER_COMMAND);

				int copiedRowCount = MathUtil.ceilDiv(this.drawListHiddenGroupCount * INTS_PER_COMMAND, COMMAND_TEXTURE_WIDTH);
				this.readCommands(this.hiddenGroupCommandBuffer, copiedRowCount);
			}
			LWJGL.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
		}
	}

	//endregion



}
