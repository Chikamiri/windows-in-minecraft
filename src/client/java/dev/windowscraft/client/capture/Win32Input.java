package dev.windowscraft.client.capture;

import com.sun.jna.Function;
import com.sun.jna.Memory;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Pointer;

/** Sends mouse messages to a window with PostMessageW, through JNA. */
public final class Win32Input {
	public static final int WM_MOUSEMOVE = 0x0200;
	public static final int WM_LBUTTONDOWN = 0x0201;
	public static final int WM_LBUTTONUP = 0x0202;
	public static final int WM_RBUTTONDOWN = 0x0204;
	public static final int WM_RBUTTONUP = 0x0205;
	public static final int WM_MBUTTONDOWN = 0x0207;
	public static final int WM_MBUTTONUP = 0x0208;
	public static final long MK_LBUTTON = 0x0001;
	public static final long MK_RBUTTON = 0x0002;
	public static final long MK_MBUTTON = 0x0010;
	private static final int DWMWA_EXTENDED_FRAME_BOUNDS = 9;
	private static Function postMessage;
	private static Function clientToScreen;
	private static Function dwmGetWindowAttribute;
	private static boolean bound;

	private Win32Input() { }

	public static synchronized boolean post(long hwnd, int msg, long wParam, int clientX, int clientY) {
		bind();
		long lParam = ((long) (clientY & 0xFFFF) << 16) | (clientX & 0xFFFF);
		Pointer handle = Pointer.createConstant(hwnd);
		return postMessage.invokeInt(new Object[] {handle, msg, wParam, lParam}) != 0;
	}

	/** Maps captured-frame pixels to client coordinates. Returns null when unavailable. */
	public static synchronized int[] toClient(long hwnd, int frameX, int frameY, int frameWidth, int frameHeight) {
		bind();
		Memory rect = new Memory(16);
		Pointer handle = Pointer.createConstant(hwnd);
		int hr = dwmGetWindowAttribute.invokeInt(new Object[] {handle, DWMWA_EXTENDED_FRAME_BOUNDS, rect, 16});
		if (hr != 0) {
			rect.close();
			return null;
		}
		int left = rect.getInt(0);
		int top = rect.getInt(4);
		int rectWidth = rect.getInt(8) - left;
		int rectHeight = rect.getInt(12) - top;
		rect.close();
		if (rectWidth <= 0 || rectHeight <= 0 || frameWidth <= 0 || frameHeight <= 0) return null;
		int screenX = left + (int) ((long) frameX * rectWidth / frameWidth);
		int screenY = top + (int) ((long) frameY * rectHeight / frameHeight);
		Memory origin = new Memory(8);
		origin.clear();
		int ok = clientToScreen.invokeInt(new Object[] {handle, origin});
		if (ok == 0) {
			origin.close();
			return null;
		}
		int clientX = screenX - origin.getInt(0);
		int clientY = screenY - origin.getInt(4);
		origin.close();
		return new int[] {clientX, clientY};
	}

	private static void bind() {
		if (bound) return;
		NativeLibrary user32 = NativeLibrary.getInstance("user32");
		NativeLibrary dwmapi = NativeLibrary.getInstance("dwmapi");
		postMessage = user32.getFunction("PostMessageW");
		clientToScreen = user32.getFunction("ClientToScreen");
		dwmGetWindowAttribute = dwmapi.getFunction("DwmGetWindowAttribute");
		bound = true;
	}
}
