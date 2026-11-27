package dev.windowscraft.client.backend;

import dev.windowscraft.WindowsCraft;
import dev.windowscraft.client.capture.NativeCapture;
import dev.windowscraft.client.capture.NativeCaptureWorker;
import dev.windowscraft.client.capture.Win32Input;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.util.Optional;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Backend for a real Windows window, captured through windowscraft_native.dll.
 */
public final class NativeWindowBackend implements WindowBackend {
	// Can be 1920, but heavier workload for GPU.
	private static final int MAX_LONG_SIDE = 1920;
	private static final int FALLBACK_WIDTH = 640;
	private static final int FALLBACK_HEIGHT = 360;
	private static final int MIN_SIZE = 64;
	private static final int MAX_SIZE = 4096;
	private static final long CAPTURE_INTERVAL_MILLIS = 16;

	private final String title;
	private final long hwnd;
	private final MemorySegment session;
	private final MemorySegment sizeSlots;
	private final MemorySegment debugStatsSlots;
	private final FrameMailbox frames = new FrameMailbox(FALLBACK_WIDTH, FALLBACK_HEIGHT);
	private final ScheduledFuture<?> captureTask;

	private volatile SourceSize sourceSize = new SourceSize(0, 0);
	private volatile RequestedSize requestedSize = new RequestedSize(0, 0);
	private volatile boolean closed;
	private volatile boolean captureFailed;
	private final AtomicLong pollCalls = new AtomicLong();
	private final AtomicLong pollProduced = new AtomicLong();
	private final AtomicLong copySucceeded = new AtomicLong();
	private final AtomicLong copyFailed = new AtomicLong();
	private final AtomicLong poolStarved = new AtomicLong();
	private final AtomicLong publishedFrames = new AtomicLong();
	private final AtomicLong renderCalls = new AtomicLong();
	private final AtomicLong renderNoFrame = new AtomicLong();
	private final AtomicLong renderStale = new AtomicLong();
	private final AtomicLong renderReady = new AtomicLong();
	private final AtomicLong textureUploads = new AtomicLong();
	private int lastMotionX = -1;
	private int lastMotionY = -1;

	private NativeWindowBackend(String title, long hwnd, MemorySegment session) {
		this.title = title;
		this.hwnd = hwnd;
		this.session = session;
		// Native size output slots. They are accessed only by the capture worker.
		this.sizeSlots = Arena.ofAuto().allocate(8, 4);
		this.debugStatsSlots = Arena.ofAuto().allocate(24, 8);
		this.captureTask = NativeCaptureWorker.scheduleWithFixedDelay(this::captureOneFrame, CAPTURE_INTERVAL_MILLIS);
	}

	/**
	 * Starts capture. Session creation is run on the same worker as polling and
	 * copying.
	 */
	public static Optional<WindowBackend> open(String title, long hwnd) throws IOException {
		try {
			MemorySegment session = NativeCaptureWorker.call(() -> {
				NativeCapture.ensureReady();
				return NativeCapture.openWindow(MemorySegment.ofAddress(hwnd));
			});
			if (session.address() == 0) {
				return Optional.empty();
			}
			System.out.println("[Wincraft capture] opened '" + title + "' hwnd=0x" + Long.toHexString(hwnd));
			return Optional.of(new NativeWindowBackend(title, hwnd, session));
		} catch (IOException e) {
			throw e;
		} catch (RuntimeException | Error e) {
			throw e;
		} catch (Exception e) {
			throw new IOException("Could not open native capture session", e);
		}
	}

	@Override
	public String title() {
		return title;
	}

	/**
	 * Polling is scheduled on NativeCaptureWorker; this method never blocks the
	 * render thread.
	 */
	@Override
	public void update() {
	}

	private void captureOneFrame() {
		if (closed || captureFailed) {
			return;
		}
		FrameMailbox.Frame frame = null;
		boolean published = false;
		long calls = pollCalls.incrementAndGet();
		try {
			boolean produced = NativeCapture.poll(session);
			if (produced) {
				pollProduced.incrementAndGet();
			}
			if (produced && NativeCapture.getSize(session, sizeSlots, sizeSlots.asSlice(4))) {
				int w = sizeSlots.get(ValueLayout.JAVA_INT, 0);
				int h = sizeSlots.get(ValueLayout.JAVA_INT, 4);
				if (w > 0 && h > 0) {
					sourceSize = new SourceSize(w, h);
				}
			}

			OutputSize output = outputSize();
			FrameMailbox.Pool pool = frames.configure(output.width, output.height);
			if (!produced) {
				return;
			}

			frame = frames.acquire(pool);
			if (frame == null) {
				poolStarved.incrementAndGet();
				return; // Minecraft is behind; skip this capture instead of blocking.
			}

			frame.pixels.clear();
			long expectedBytes = (long) frame.width * frame.height * 4;
			long written = NativeCapture.copyRgbaScaled(session, MemorySegment.ofBuffer(frame.pixels),
					frame.pixels.capacity(), frame.width, frame.height);
			if (written != expectedBytes) {
				copyFailed.incrementAndGet();
				return;
			}

			copySucceeded.incrementAndGet();
			frame.pixels.position(0);
			frame.pixels.limit((int) written);
			frames.publish(pool, frame);
			publishedFrames.incrementAndGet();
			published = true;
		} catch (Throwable t) {
			captureFailed = true;
			System.out.println("[Wincraft capture] FAILED '" + title + "': " + t);
			WindowsCraft.LOGGER.error("Native capture worker failed for '{}'", title, t);
		} finally {
			if (frame != null && !published) {
				frames.release(frame);
			}
			if (calls % 120 == 0) {
				NativeCapture.getDebugStats(session, debugStatsSlots, debugStatsSlots.asSlice(8), debugStatsSlots.asSlice(16));
				SourceSize source = sourceSize;
				OutputSize output = outputSize();
				System.out.println("[Wincraft capture] '" + title + "' polls=" + calls
						+ " pollFrames=" + pollProduced.get()
						+ " copied=" + copySucceeded.get()
						+ " copyFailed=" + copyFailed.get()
						+ " published=" + publishedFrames.get()
						+ " poolStarved=" + poolStarved.get()
						+ " wgcFrames=" + debugStatsSlots.get(ValueLayout.JAVA_LONG, 0)
						+ " mappedFrames=" + debugStatsSlots.get(ValueLayout.JAVA_LONG, 8)
						+ " mapFailures=" + debugStatsSlots.get(ValueLayout.JAVA_LONG, 16)
						+ " source=" + source.width + "x" + source.height
						+ " output=" + output.width + "x" + output.height
						+ " freeBuffers=" + frames.freeBufferCount()
						+ " pending=" + frames.hasLatestFrame()
						+ " failed=" + captureFailed);
			}
		}
	}

	@Override
	public int width() {
		return outputSize().width;
	}

	@Override
	public int height() {
		return outputSize().height;
	}

	@Override
	public void resize(int newWidth, int newHeight) {
		requestedSize = new RequestedSize(clamp(newWidth), clamp(newHeight));
	}

	@Override
	public void pointerMotion(int x, int y) {
		SourceSize source = sourceSize;
		if (closed || source.width <= 0) {
			return;
		}
		int[] sourcePixel = textureToSource(x, y, source);
		if (sourcePixel[0] == lastMotionX && sourcePixel[1] == lastMotionY) {
			return;
		}
		lastMotionX = sourcePixel[0];
		lastMotionY = sourcePixel[1];
		post(Win32Input.WM_MOUSEMOVE, 0, sourcePixel[0], sourcePixel[1], source);
	}

	@Override
	public void pointerButton(int x, int y, int button, boolean pressed) {
		SourceSize source = sourceSize;
		if (closed || source.width <= 0) {
			return;
		}

		int down;
		int up;
		long flag;
		switch (button) {
			case 0 -> {
				down = Win32Input.WM_LBUTTONDOWN;
				up = Win32Input.WM_LBUTTONUP;
				flag = Win32Input.MK_LBUTTON;
			}
			case 1 -> {
				down = Win32Input.WM_RBUTTONDOWN;
				up = Win32Input.WM_RBUTTONUP;
				flag = Win32Input.MK_RBUTTON;
			}
			case 2 -> {
				down = Win32Input.WM_MBUTTONDOWN;
				up = Win32Input.WM_MBUTTONUP;
				flag = Win32Input.MK_MBUTTON;
			}
			default -> {
				return;
			}
		}

		int[] sourcePixel = textureToSource(x, y, source);
		post(Win32Input.WM_MOUSEMOVE, 0, sourcePixel[0], sourcePixel[1], source);
		post(pressed ? down : up, pressed ? flag : 0, sourcePixel[0], sourcePixel[1], source);
	}

	@Override
	public boolean renderFrame(ByteBuffer dst) {
		long calls = renderCalls.incrementAndGet();
		FrameMailbox.Frame frame = frames.takeLatest();
		if (frame == null) {
			renderNoFrame.incrementAndGet();
			logRenderStats(calls);
			return false;
		}
		try {
			if (frame.width != width() || frame.height != height() || dst.capacity() < frame.pixels.limit()) {
				renderStale.incrementAndGet();
				return false; // A resize raced this frame; wait for one at the new dimensions.
			}
			dst.clear();
			dst.put(frame.pixels.duplicate());
			renderReady.incrementAndGet();
			return true;
		} finally {
			frames.release(frame);
			logRenderStats(calls);
		}
	}

	@Override
	public void frameUploaded() {
		textureUploads.incrementAndGet();
	}

	private void logRenderStats(long calls) {
		if (calls % 120 == 0) {
			System.out.println("[Wincraft render] '" + title + "' refreshes=" + calls
					+ " ready=" + renderReady.get()
					+ " noFrame=" + renderNoFrame.get()
					+ " stale=" + renderStale.get()
					+ " uploads=" + textureUploads.get());
		}
	}

	@Override
	public void close() {
		if (closed) {
			return;
		}
		closed = true;
		captureTask.cancel(false);
		System.out.println("[Wincraft capture] closing '" + title + "'");
		try {
			// The single-thread executor runs this after any capture already in progress.
			NativeCaptureWorker.call(() -> {
				NativeCapture.closeWindow(session);
				return null;
			});
		} catch (RuntimeException | Error e) {
			throw e;
		} catch (Exception e) {
			throw new IllegalStateException("Could not close native capture session", e);
		}
	}

	private int[] textureToSource(int x, int y, SourceSize source) {
		int surfaceWidth = width();
		int surfaceHeight = height();
		int sx = Math.max(0, Math.min(source.width - 1, x * source.width / surfaceWidth));
		int sy = Math.max(0, Math.min(source.height - 1, y * source.height / surfaceHeight));
		return new int[] { sx, sy };
	}

	private void post(int msg, long flags, int sourceX, int sourceY, SourceSize source) {
		int[] client = Win32Input.toClient(hwnd, sourceX, sourceY, source.width, source.height);
		if (client != null) {
			Win32Input.post(hwnd, msg, flags, client[0], client[1]);
		}
	}

	private OutputSize outputSize() {
		RequestedSize requested = requestedSize;
		if (requested.width > 0) {
			return new OutputSize(requested.width, requested.height);
		}
		SourceSize source = sourceSize;
		if (source.width <= 0 || source.height <= 0) {
			return new OutputSize(FALLBACK_WIDTH, FALLBACK_HEIGHT);
		}
		int longSide = Math.max(source.width, source.height);
		if (longSide <= MAX_LONG_SIDE) {
			return new OutputSize(source.width, source.height);
		}
		return new OutputSize(Math.max(1, source.width * MAX_LONG_SIDE / longSide),
				Math.max(1, source.height * MAX_LONG_SIDE / longSide));
	}

	private static int clamp(int value) {
		return Math.max(MIN_SIZE, Math.min(MAX_SIZE, value));
	}

	private record SourceSize(int width, int height) {
	}

	private record RequestedSize(int width, int height) {
	}

	private record OutputSize(int width, int height) {
	}
}
