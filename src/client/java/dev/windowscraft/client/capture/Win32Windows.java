package dev.windowscraft.client.capture;

import com.sun.jna.Function;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Pointer;
import java.util.ArrayList;
import java.util.List;

/** Lists visible top-level windows by calling user32 and dwmapi through JNA. */
public final class Win32Windows {
	public record Info(long hwnd, String title) { }

	private static final int GW_HWNDNEXT = 2;
	private static final int DWMWA_CLOAKED = 14;
	private static final String EXCLUDED_TITLE = "Program Manager";
	private static Function getTopWindow;
	private static Function getWindow;
	private static Function isWindowVisible;
	private static Function getWindowTextLength;
	private static Function getWindowText;
	private static Function getWindowThreadProcessId;
	private static Function dwmGetWindowAttribute;
	private static boolean bound;

	private Win32Windows() { }

	public static synchronized List<Info> visibleTopLevel() {
		bind();
		long ownPid = ProcessHandle.current().pid();
		List<Info> result = new ArrayList<>();
		Memory scratch = new Memory(8);
		Pointer hwnd = getTopWindow.invokePointer(new Object[] {Pointer.NULL});
		while (hwnd != null && Pointer.nativeValue(hwnd) != 0L) {
			Info info = describe(scratch, hwnd, ownPid);
			if (info != null) result.add(info);
			hwnd = getWindow.invokePointer(new Object[] {hwnd, GW_HWNDNEXT});
		}
		scratch.close();
		return result;
	}

	private static Info describe(Memory scratch, Pointer hwnd, long ownPid) {
		if (isWindowVisible.invokeInt(new Object[] {hwnd}) == 0) return null;
		scratch.clear();
		int threadId = getWindowThreadProcessId.invokeInt(new Object[] {hwnd, scratch});
		int pid = scratch.getInt(0);
		if ((Integer.toUnsignedLong(pid) == ownPid) || threadId == 0) return null;

		scratch.clear();
		int hr = dwmGetWindowAttribute.invokeInt(new Object[] {hwnd, DWMWA_CLOAKED, scratch, 4});
		if (hr == 0 && scratch.getInt(0) != 0) return null;

		int length = getWindowTextLength.invokeInt(new Object[] {hwnd});
		if (length <= 0) return null;
		Memory buffer = new Memory((long) (length + 1) * Native.WCHAR_SIZE);
		int copied = getWindowText.invokeInt(new Object[] {hwnd, buffer, length + 1});
		if (copied <= 0) {
			buffer.close();
			return null;
		}
		String title = buffer.getWideString(0);
		buffer.close();
		if (title.isBlank() || EXCLUDED_TITLE.equals(title)) return null;
		return new Info(Pointer.nativeValue(hwnd), title);
	}

	private static void bind() {
		if (bound) return;
		NativeLibrary user32 = NativeLibrary.getInstance("user32");
		NativeLibrary dwmapi = NativeLibrary.getInstance("dwmapi");
		getTopWindow = user32.getFunction("GetTopWindow");
		getWindow = user32.getFunction("GetWindow");
		isWindowVisible = user32.getFunction("IsWindowVisible");
		getWindowTextLength = user32.getFunction("GetWindowTextLengthW");
		getWindowText = user32.getFunction("GetWindowTextW");
		getWindowThreadProcessId = user32.getFunction("GetWindowThreadProcessId");
		dwmGetWindowAttribute = dwmapi.getFunction("DwmGetWindowAttribute");
		bound = true;
	}
}
