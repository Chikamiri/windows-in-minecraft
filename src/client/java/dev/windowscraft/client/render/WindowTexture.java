package dev.windowscraft.client.render;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.TextureUtil;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.server.packs.resources.ResourceManager;
import org.lwjgl.opengl.EXTMemoryObject;
import org.lwjgl.opengl.EXTMemoryObjectWin32;
import org.lwjgl.opengl.EXTWin32KeyedMutex;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL32;

/** Dynamic RGBA texture used for a captured desktop window. */
public final class WindowTexture extends AbstractTexture {
	private int width;
	private int height;
	private int cpuTextureId = -1;
	private ByteBuffer pixels;
	private boolean closed;
	private boolean gpuInterop;
	private GpuSlot[] gpuSlots;
	private final ArrayDeque<GpuSlot> retiredGpuSlots = new ArrayDeque<>();
	private int activeGpuSlot = -1;

	private static final class GpuSlot {
		int memoryObject;
		int textureId;
		boolean locked;
		long fence;
	}

	public WindowTexture(int width, int height) {
		allocate(width, height);
	}

	public WindowTexture(int width, int height, long[] sharedHandles) {
		if (sharedHandles.length < 2 || !GL.getCapabilities().GL_EXT_memory_object_win32
				|| !GL.getCapabilities().GL_EXT_win32_keyed_mutex) {
			throw new IllegalStateException("D3D11/OpenGL external-memory extensions are unavailable");
		}
		this.width = width;
		this.height = height;
		this.gpuInterop = true;
		this.gpuSlots = new GpuSlot[sharedHandles.length];
		while (GL11.glGetError() != GL11.GL_NO_ERROR) { }
		try {
			for (int i = 0; i < sharedHandles.length; i++) importGpuSlot(i, sharedHandles[i]);
		} catch (RuntimeException | Error t) {
			releaseGpuSlots();
			throw t;
		}
	}

	private void importGpuSlot(int index, long sharedHandle) {
		if (sharedHandle == 0L) throw new IllegalStateException("D3D11 returned an empty shared texture handle");
		GpuSlot slot = gpuSlots[index] = new GpuSlot();
		slot.textureId = TextureUtil.generateTextureId();
		slot.memoryObject = EXTMemoryObject.glCreateMemoryObjectsEXT();
		if (slot.textureId == 0 || slot.memoryObject == 0) throw new IllegalStateException("Could not allocate OpenGL interop objects");
		EXTMemoryObject.glMemoryObjectParameteriEXT(slot.memoryObject,
				EXTMemoryObject.GL_DEDICATED_MEMORY_OBJECT_EXT, GL11.GL_TRUE);
		EXTMemoryObjectWin32.glImportMemoryWin32HandleEXT(slot.memoryObject, 0L,
				EXTMemoryObjectWin32.GL_HANDLE_TYPE_D3D11_IMAGE_EXT, sharedHandle);
		GlStateManager._bindTexture(slot.textureId);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, 0x8E42, GL11.GL_BLUE);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, 0x8E44, GL11.GL_RED);
		EXTMemoryObject.glTexStorageMem2DEXT(GL11.GL_TEXTURE_2D, 1, GL11.GL_RGBA8,
				width, height, slot.memoryObject, 0L);
		int error = GL11.glGetError();
		if (error != GL11.GL_NO_ERROR) throw new IllegalStateException("OpenGL rejected D3D11 slot " + index + " (0x" + Integer.toHexString(error) + ")");
	}

	@Override
	public int getId() {
		if (gpuInterop) return activeGpuSlot >= 0 ? gpuSlots[activeGpuSlot].textureId : -1;
		return cpuTextureId;
	}

	@Override
	public void load(ResourceManager resourceManager) throws IOException {
		// This texture is populated directly from the native capture backend.
	}

	public boolean isGpuInterop() { return gpuInterop; }
	public boolean isGpuLocked() { return activeGpuSlot >= 0; }

	/** Switches to a completed ring slot while the previous slot retires behind a GL fence. */
	public boolean activateGpuSlot(int index) {
		if (!gpuInterop || index < 0 || index >= gpuSlots.length) return false;
		pollRetiredGpuSlots();
		GpuSlot next = gpuSlots[index];
		if (next.locked || !EXTWin32KeyedMutex.glAcquireKeyedMutexWin32EXT(next.memoryObject, 1L, 1)) return false;
		next.locked = true;
		if (activeGpuSlot >= 0) {
			GpuSlot previous = gpuSlots[activeGpuSlot];
			previous.fence = GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
			if (previous.fence == 0L) {
				EXTWin32KeyedMutex.glReleaseKeyedMutexWin32EXT(next.memoryObject, 0L);
				next.locked = false;
				return false;
			}
			retiredGpuSlots.addLast(previous);
		}
		activeGpuSlot = index;
		return true;
	}

	public void pollRetiredGpuSlots() {
		while (!retiredGpuSlots.isEmpty()) {
			GpuSlot slot = retiredGpuSlots.peekFirst();
			int result = GL32.glClientWaitSync(slot.fence, 0, 0L);
			if (result != GL32.GL_ALREADY_SIGNALED && result != GL32.GL_CONDITION_SATISFIED) break;
			GL32.glDeleteSync(slot.fence);
			slot.fence = 0L;
			EXTWin32KeyedMutex.glReleaseKeyedMutexWin32EXT(slot.memoryObject, 0L);
			slot.locked = false;
			retiredGpuSlots.removeFirst();
		}
	}

	public void finishGpuUse() {
		if (!gpuInterop) return;
		GL11.glFinish();
		while (!retiredGpuSlots.isEmpty()) {
			GpuSlot slot = retiredGpuSlots.removeFirst();
			if (slot.fence != 0L) GL32.glDeleteSync(slot.fence);
			slot.fence = 0L;
			if (slot.locked) EXTWin32KeyedMutex.glReleaseKeyedMutexWin32EXT(slot.memoryObject, 0L);
			slot.locked = false;
		}
		if (activeGpuSlot >= 0) {
			GpuSlot active = gpuSlots[activeGpuSlot];
			if (active.locked) EXTWin32KeyedMutex.glReleaseKeyedMutexWin32EXT(active.memoryObject, 0L);
			active.locked = false;
			activeGpuSlot = -1;
		}
	}

	public void fallbackToCpu(int outputWidth, int outputHeight) {
		if (!gpuInterop) return;
		finishGpuUse();
		releaseGpuSlots();
		gpuSlots = null;
		gpuInterop = false;
		pixels = null;
		allocate(outputWidth, outputHeight);
	}

	public int width() { return width; }
	public int height() { return height; }

	public ByteBuffer pixels() {
		if (gpuInterop) throw new IllegalStateException("GPU interop texture has no CPU pixel buffer");
		pixels.clear();
		return pixels;
	}

	public void resize(int newWidth, int newHeight) {
		if (gpuInterop || (newWidth == width && newHeight == height)) return;
		releaseCpuTexture();
		allocate(newWidth, newHeight);
	}

	public void upload() {
		if (gpuInterop || closed || cpuTextureId < 0) return;
		GlStateManager._bindTexture(cpuTextureId);
		pixels.position(0);

		// This upload uses a client-memory ByteBuffer. If another renderer left a
		// pixel-unpack buffer bound, OpenGL interprets the buffer address as a PBO
		// offset, which can upload unrelated texture data or crash the driver.
		int previousUnpackBuffer = GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING);
		int previousAlignment = GL11.glGetInteger(GL11.GL_UNPACK_ALIGNMENT);
		int previousRowLength = GL11.glGetInteger(GL12.GL_UNPACK_ROW_LENGTH);
		int previousSkipRows = GL11.glGetInteger(GL12.GL_UNPACK_SKIP_ROWS);
		int previousSkipPixels = GL11.glGetInteger(GL12.GL_UNPACK_SKIP_PIXELS);
		try {
			GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
			GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
			GL11.glPixelStorei(GL12.GL_UNPACK_ROW_LENGTH, 0);
			GL11.glPixelStorei(GL12.GL_UNPACK_SKIP_ROWS, 0);
			GL11.glPixelStorei(GL12.GL_UNPACK_SKIP_PIXELS, 0);
			GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, width, height,
					GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
		} finally {
			GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, previousAlignment);
			GL11.glPixelStorei(GL12.GL_UNPACK_ROW_LENGTH, previousRowLength);
			GL11.glPixelStorei(GL12.GL_UNPACK_SKIP_ROWS, previousSkipRows);
			GL11.glPixelStorei(GL12.GL_UNPACK_SKIP_PIXELS, previousSkipPixels);
			GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, previousUnpackBuffer);
		}
	}

	private void allocate(int newWidth, int newHeight) {
		width = newWidth;
		height = newHeight;
		closed = false;
		cpuTextureId = TextureUtil.generateTextureId();
		GlStateManager._bindTexture(cpuTextureId);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
		int previousUnpackBuffer = GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING);
		try {
			GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
			GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, width, height, 0,
					GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
		} finally {
			GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, previousUnpackBuffer);
		}
		pixels = ByteBuffer.allocateDirect(width * height * 4);
		while (pixels.hasRemaining()) {
			pixels.put((byte) 0).put((byte) 0).put((byte) 0).put((byte) 255);
		}
		upload();
	}

	private void releaseCpuTexture() {
		if (cpuTextureId >= 0) TextureUtil.releaseTextureId(cpuTextureId);
		cpuTextureId = -1;
	}

	private void releaseGpuSlots() {
		if (gpuSlots == null) return;
		for (GpuSlot slot : gpuSlots) {
			if (slot == null) continue;
			if (slot.fence != 0L) GL32.glDeleteSync(slot.fence);
			if (slot.textureId >= 0) TextureUtil.releaseTextureId(slot.textureId);
			if (slot.memoryObject != 0) EXTMemoryObject.glDeleteMemoryObjectsEXT(slot.memoryObject);
		}
		retiredGpuSlots.clear();
		activeGpuSlot = -1;
	}

	@Override
	public void close() {
		if (closed) return;
		closed = true;
		finishGpuUse();
		if (gpuInterop) {
			releaseGpuSlots();
			gpuSlots = null;
			gpuInterop = false;
		} else {
			releaseCpuTexture();
		}
		pixels = null;
	}
}
