package dev.windowscraft.client.render;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.textures.TextureFormat;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import dev.windowscraft.client.mixin.IGlTextureMixin;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import net.minecraft.client.renderer.texture.AbstractTexture;
import org.lwjgl.opengl.EXTMemoryObject;
import org.lwjgl.opengl.EXTMemoryObjectWin32;
import org.lwjgl.opengl.EXTWin32KeyedMutex;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL32;

/**
 * GPU texture that holds one window's pixels. It is registered with the TextureManager
 * under its own id, so the world renderer can sample it by identifier.
 *
 * Pixels are RGBA8. The CPU-side buffer is written by the window backend, then uploaded
 * with upload(). resize() recreates the GPU texture in place, so the registration stays valid.
 */
public final class WindowTexture extends AbstractTexture {
	private int width;
	private int height;
	private ByteBuffer pixels;
	private boolean closed;
	private boolean gpuInterop;
	private GpuSlot[] gpuSlots;
	private final ArrayDeque<RetiredGpuSlot> retiredGpuSlots = new ArrayDeque<>();
	private int activeGpuSlot = -1;

	private static final class GpuSlot {
		int memoryObject;
		int rawTextureId;
		GpuTexture texture;
		GpuTextureView view;
		boolean locked;
		long fence;
	}

	private record RetiredGpuSlot(GpuSlot slot) { }

	public WindowTexture(int width, int height) {
		allocate(width, height);
	}

	/** Imports a ring of shared D3D11 textures into the current OpenGL context. */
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
			sampler = RenderSystem.getSamplerCache().getSampler(AddressMode.CLAMP_TO_EDGE,
					AddressMode.CLAMP_TO_EDGE, FilterMode.LINEAR, FilterMode.LINEAR, false);
		} catch (RuntimeException | Error t) {
			releaseGpuSlots();
			throw t;
		}
	}

	private void importGpuSlot(int index, long sharedHandle) {
		if (sharedHandle == 0L) throw new IllegalStateException("D3D11 returned an empty shared texture handle");
		GpuSlot slot = gpuSlots[index] = new GpuSlot();
		int textureId = GlStateManager._genTexture();
		slot.rawTextureId = textureId;
		slot.memoryObject = EXTMemoryObject.glCreateMemoryObjectsEXT();
		if (textureId == 0 || slot.memoryObject == 0) {
			if (textureId != 0) GlStateManager._deleteTexture(textureId);
			throw new IllegalStateException("Could not allocate OpenGL interop objects");
		}
		EXTMemoryObject.glMemoryObjectParameteriEXT(slot.memoryObject,
				EXTMemoryObject.GL_DEDICATED_MEMORY_OBJECT_EXT, GL11.GL_TRUE);
		EXTMemoryObjectWin32.glImportMemoryWin32HandleEXT(slot.memoryObject, 0L,
				EXTMemoryObjectWin32.GL_HANDLE_TYPE_D3D11_IMAGE_EXT, sharedHandle);
		GlStateManager._bindTexture(textureId);
		GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
		GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
		GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
		GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
		GlStateManager._texParameter(GL11.GL_TEXTURE_2D, 0x8E42, GL11.GL_BLUE);
		GlStateManager._texParameter(GL11.GL_TEXTURE_2D, 0x8E44, GL11.GL_RED);
		EXTMemoryObject.glTexStorageMem2DEXT(GL11.GL_TEXTURE_2D, 1, GL11.GL_RGBA8,
				width, height, slot.memoryObject, 0L);
		int error = GL11.glGetError();
		if (error != GL11.GL_NO_ERROR) {
			GlStateManager._deleteTexture(textureId);
			throw new IllegalStateException("OpenGL rejected D3D11 slot " + index + " (0x" + Integer.toHexString(error) + ")");
		}
		slot.texture = IGlTextureMixin.windowscraft$create(GpuTexture.USAGE_TEXTURE_BINDING,
				"windowscraft-d3d11-import-" + index, TextureFormat.RGBA8, width, height, 1, 1, textureId);
		slot.rawTextureId = 0;
		slot.view = RenderSystem.getDevice().createTextureView(slot.texture);
	}

	public boolean isGpuInterop() {
		return gpuInterop;
	}

	public boolean isGpuLocked() {
		return activeGpuSlot >= 0;
	}

	/** Makes a completed slot active while retaining the old image until its GL reads finish. */
	public boolean activateGpuSlot(int index) {
		if (!gpuInterop) return false;
		if (index < 0 || index >= gpuSlots.length) return false;
		pollRetiredGpuSlots();
		GpuSlot next = gpuSlots[index];
		if (next.locked) return false;
		if (!EXTWin32KeyedMutex.glAcquireKeyedMutexWin32EXT(next.memoryObject, 1L, 1)) return false;
		next.locked = true;
		if (activeGpuSlot >= 0) {
			GpuSlot previous = gpuSlots[activeGpuSlot];
			previous.fence = GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
			if (previous.fence == 0L) {
				EXTWin32KeyedMutex.glReleaseKeyedMutexWin32EXT(next.memoryObject, 0L);
				next.locked = false;
				return false;
			}
			retiredGpuSlots.addLast(new RetiredGpuSlot(previous));
		}
		activeGpuSlot = index;
		texture = next.texture;
		textureView = next.view;
		return true;
	}

	/** Frees retired slots only after the queued Minecraft draw has finished sampling them. */
	public void pollRetiredGpuSlots() {
		while (!retiredGpuSlots.isEmpty()) {
			GpuSlot slot = retiredGpuSlots.peekFirst().slot();
			int result = GL32.glClientWaitSync(slot.fence, 0, 0L);
			if (result != GL32.GL_ALREADY_SIGNALED && result != GL32.GL_CONDITION_SATISFIED) break;
			GL32.glDeleteSync(slot.fence);
			slot.fence = 0L;
			EXTWin32KeyedMutex.glReleaseKeyedMutexWin32EXT(slot.memoryObject, 0L);
			slot.locked = false;
			retiredGpuSlots.removeFirst();
		}
	}

	/** Ensures queued GL reads and the keyed-mutex release finish before session teardown. */
	public void finishGpuUse() {
		if (!gpuInterop) return;
		GL11.glFinish();
		while (!retiredGpuSlots.isEmpty()) {
			GpuSlot slot = retiredGpuSlots.removeFirst().slot();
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

	/** Discards the external image and allocates the normal CPU-upload texture. */
	public void fallbackToCpu(int outputWidth, int outputHeight) {
		if (!gpuInterop) return;
		finishGpuUse();
		releaseGpu();
		gpuInterop = false;
		pixels = null;
		allocate(outputWidth, outputHeight);
	}

	public int width() {
		return width;
	}

	public int height() {
		return height;
	}

	/** CPU-side RGBA8 buffer. Position is reset to 0 for each call. */
	public ByteBuffer pixels() {
		if (gpuInterop) throw new IllegalStateException("GPU interop texture has no CPU pixel buffer");
		pixels.clear();
		return pixels;
	}

	/** Recreates the GPU texture and CPU buffer when the size changes. */
	public void resize(int newWidth, int newHeight) {
		if (gpuInterop) return; // The shared D3D11 resource keeps the source dimensions; the quad scales it.
		if (newWidth == width && newHeight == height) {
			return;
		}
		releaseGpu();
		allocate(newWidth, newHeight);
	}

	/** Copies the CPU buffer to the GPU texture. Call after the backend wrote a new frame. */
	public void upload() {
		if (gpuInterop) return;
		if (closed || texture == null) {
			return;
		}
		pixels.clear();
		RenderSystem.getDevice().createCommandEncoder().writeToTexture(texture, pixels, NativeImage.Format.RGBA, 0, 0, 0, 0, width, height);
	}

	private void allocate(int newWidth, int newHeight) {
		this.width = newWidth;
		this.height = newHeight;
		this.closed = false;

		texture = RenderSystem.getDevice().createTexture(
				"windowscraft-window-" + newWidth + "x" + newHeight,
				GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
				TextureFormat.RGBA8,
				newWidth,
				newHeight,
				1,
				1);
		textureView = RenderSystem.getDevice().createTextureView(texture);
		sampler = RenderSystem.getSamplerCache().getSampler(AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE, FilterMode.LINEAR, FilterMode.NEAREST, false);
		pixels = ByteBuffer.allocateDirect(newWidth * newHeight * 4);

		// Opaque black until the first frame arrives. A transparent texture is discarded by the
		// cutout shader, which made new windows look missing.
		while (pixels.hasRemaining()) {
			pixels.put((byte) 0);
			pixels.put((byte) 0);
			pixels.put((byte) 0);
			pixels.put((byte) 255);
		}
		upload();
	}

	private void releaseGpu() {
		if (gpuSlots != null) {
			releaseGpuSlots();
			texture = null;
			textureView = null;
			gpuSlots = null;
			return;
		}
		if (textureView != null) {
			textureView.close();
			textureView = null;
		}
		if (texture != null) {
			texture.close();
			texture = null;
		}
	}

	private void releaseGpuSlots() {
		if (gpuSlots == null) return;
		for (GpuSlot slot : gpuSlots) {
			if (slot == null) continue;
			if (slot.view != null) slot.view.close();
			if (slot.texture != null) slot.texture.close();
			else if (slot.rawTextureId != 0) GlStateManager._deleteTexture(slot.rawTextureId);
			if (slot.memoryObject != 0) EXTMemoryObject.glDeleteMemoryObjectsEXT(slot.memoryObject);
		}
		retiredGpuSlots.clear();
	}

	/** Idempotent. Frees GPU resources. Called by the TextureManager on release. */
	@Override
	public void close() {
		if (closed) {
			return;
		}
		closed = true;
		finishGpuUse();
		releaseGpu();
		pixels = null;
	}
}
