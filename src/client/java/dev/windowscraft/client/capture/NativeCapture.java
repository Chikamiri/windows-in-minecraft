package dev.windowscraft.client.capture;

import com.sun.jna.Function;
import com.sun.jna.Native;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Pointer;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** JNA bindings to windowscraft_native.dll (native/src/exports.cpp). */
public final class NativeCapture {
	private static final String DLL_RESOURCE = "/natives/windows-x64/windowscraft_native.dll";
	private static NativeLibrary library;
	private static Function initHandle;
	private static Function shutdownHandle;
	private static Function openWindowHandle;
	private static Function openGpuWindowHandle;
	private static Function gpuSharedHandle;
	private static Function gpuRefreshHandle;
	private static Function gpuSizeHandle;
	private static Function closeWindowHandle;
	private static Function pollHandle;
	private static Function getSizeHandle;
	private static Function getDebugStatsHandle;
	private static Function copyRgbaScaledHandle;
	private static Function clickHandle;
	private static boolean loaded;
	private static boolean initialized;

	private NativeCapture() {
	}

	public static synchronized void ensureReady() throws IOException {
		if (!loaded)
			load();
		if (!initialized) {
			if (initHandle.invokeInt(new Object[0]) == 0) {
				throw new IllegalStateException("wc_init failed, see the native log");
			}
			initialized = true;
		}
	}

	private static void load() throws IOException {
		library = NativeLibrary.getInstance(extractDll().toString());
		initHandle = bind("wc_init");
		shutdownHandle = bind("wc_shutdown");
		openWindowHandle = bind("wc_open_window");
		openGpuWindowHandle = bind("wc_open_gpu_window");
		gpuSharedHandle = bind("wc_gpu_shared_handle");
		gpuRefreshHandle = bind("wc_gpu_refresh");
		gpuSizeHandle = bind("wc_gpu_size");
		closeWindowHandle = bind("wc_close");
		pollHandle = bind("wc_poll");
		getSizeHandle = bind("wc_get_size");
		getDebugStatsHandle = bind("wc_get_debug_stats");
		copyRgbaScaledHandle = bind("wc_copy_rgba_scaled");
		clickHandle = bind("wc_click");
		loaded = true;
	}

	public static synchronized void shutdown() {
		if (!initialized)
			return;
		shutdownHandle.invokeVoid(new Object[0]);
		initialized = false;
	}

	public static Pointer openWindow(Pointer hwnd) {
		return openWindow(hwnd, false);
	}

	public static Pointer openWindow(Pointer hwnd, boolean gpuInterop) {
		return (gpuInterop ? openGpuWindowHandle : openWindowHandle).invokePointer(new Object[] { hwnd });
	}

	public static Pointer gpuSharedHandle(Pointer session, int index) {
		return gpuSharedHandle.invokePointer(new Object[] { session, index });
	}

	/** Returns a slot index, -1 when no frame/slot is ready, or -2 on failure. */
	public static int gpuRefresh(Pointer session) {
		return gpuRefreshHandle.invokeInt(new Object[] { session });
	}

	public static boolean gpuSize(Pointer session, Pointer width, Pointer height) {
		return gpuSizeHandle.invokeInt(new Object[] { session, width, height }) != 0;
	}

	public static void closeWindow(Pointer session) {
		closeWindowHandle.invokeVoid(new Object[] { session });
	}

	public static boolean poll(Pointer session) {
		return pollHandle.invokeInt(new Object[] { session }) != 0;
	}

	public static boolean getSize(Pointer session, Pointer width, Pointer height) {
		return getSizeHandle.invokeInt(new Object[] { session, width, height }) != 0;
	}

	public static void getDebugStats(Pointer session, Pointer wgcFrames, Pointer mappedFrames, Pointer mapFailures) {
		getDebugStatsHandle.invokeVoid(new Object[] { session, wgcFrames, mappedFrames, mapFailures });
	}

	public static long copyRgbaScaled(Pointer session, ByteBuffer dst, long capacity, int width, int height) {
		if (!dst.isDirect())
			throw new IllegalArgumentException("Capture destination must be a direct ByteBuffer");
		Pointer address = Native.getDirectBufferPointer(dst);
		return copyRgbaScaledHandle.invokeLong(new Object[] { session, address, capacity, width, height });
	}

	public static boolean click(Pointer hwnd, int x, int y) {
		return clickHandle.invokeInt(new Object[] { hwnd, x, y }) != 0;
	}

	private static Path extractDll() throws IOException {
		try (InputStream in = NativeCapture.class.getResourceAsStream(DLL_RESOURCE)) {
			if (in == null)
				throw new IOException("Missing " + DLL_RESOURCE + ". Build the native project first, see README");
			Path path = Files.createTempFile("windowscraft_native", ".dll");
			path.toFile().deleteOnExit();
			Files.copy(in, path, StandardCopyOption.REPLACE_EXISTING);
			return path;
		}
	}

	private static Function bind(String name) {
		return library.getFunction(name);
	}
}
