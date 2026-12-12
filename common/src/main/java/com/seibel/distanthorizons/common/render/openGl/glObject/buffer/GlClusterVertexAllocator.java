package com.seibel.distanthorizons.common.render.openGl.glObject.buffer;

import com.seibel.distanthorizons.api.enums.config.EDhApiGpuUploadMethod;
import com.seibel.distanthorizons.common.render.openGl.glObject.GLProxy;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.LodQuadBuilder;
import com.seibel.distanthorizons.core.render.renderer.AbstractClusterVertexAllocator;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL31;

import java.nio.ByteBuffer;

import static com.seibel.distanthorizons.lwjgl.LWJGLServiceProvider.LWJGL;

/** GPU buffers for DH's LOD vertices. */
public class GlClusterVertexAllocator extends AbstractClusterVertexAllocator<GLVertexBuffer>
{
	public static final GlClusterVertexAllocator INSTANCE = new GlClusterVertexAllocator();
	
	
	
	private GlClusterVertexAllocator() { }
	
	@Override
	protected GLVertexBuffer createOwnBuffer(ByteBuffer vertexData, int bytesPerVertex)
	{
		EDhApiGpuUploadMethod uploadMethod = GLProxy.getInstance().getGpuUploadMethod();
		GLVertexBuffer buffer = new GLVertexBuffer(uploadMethod == EDhApiGpuUploadMethod.BUFFER_STORAGE);
		buffer.uploadBuffer(vertexData, vertexData.remaining() / bytesPerVertex, uploadMethod, LodQuadBuilder.getMaxBufferByteSize());
		return buffer;
	}

	@Override
	protected GLVertexBuffer createArenaBuffer(long byteCount)
	{
		GLVertexBuffer buffer = new GLVertexBuffer(false);
		LWJGL.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, buffer.getId());
		LWJGL.glBufferData(GL31.GL_COPY_WRITE_BUFFER, byteCount, GL15.GL_STATIC_DRAW);
		return buffer;
	}
	
	@Override
	protected void writeBuffer(GLVertexBuffer buffer, long byteOffset, ByteBuffer data)
	{
		LWJGL.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, buffer.getId());
		if (GLBuffer.shouldUploadToGpuInChunks(data.remaining()))
		{
			GLBuffer.subDataUploadInChunks(GL31.GL_COPY_WRITE_BUFFER, (int) byteOffset, data, GLBuffer.MAC_UPLOAD_CHUNK_BYTES);
		}
		else
		{
			LWJGL.glBufferSubData(GL31.GL_COPY_WRITE_BUFFER, byteOffset, data);
		}
	}
	
	@Override
	protected void copyBuffer(GLVertexBuffer source, long sourceByteOffset, GLVertexBuffer destination, long destinationByteOffset, long byteCount)
	{
		LWJGL.glBindBuffer(GL31.GL_COPY_READ_BUFFER, source.getId());
		LWJGL.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, destination.getId());
		LWJGL.glCopyBufferSubData(GL31.GL_COPY_READ_BUFFER, GL31.GL_COPY_WRITE_BUFFER, sourceByteOffset, destinationByteOffset, byteCount);
	}
	
	@Override
	protected void closeBuffer(GLVertexBuffer buffer) { buffer.close(); }
	
}
