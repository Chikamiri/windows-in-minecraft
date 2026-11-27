package dev.windowscraft.client.backend;

import java.nio.ByteBuffer;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicReference;

/** Three-buffer, latest-frame handoff between one capture producer and the render thread. */
final class FrameMailbox {
	private static final int BUFFER_COUNT = 3;
	private volatile Pool pool;

	FrameMailbox(int width, int height) {
		pool = new Pool(width, height);
	}

	/** Called by the capture worker when the desired output size changes. */
	Pool configure(int width, int height) {
		Pool current = pool;
		if (current.width != width || current.height != height) {
			Pool replacement = new Pool(width, height);
			pool = replacement;
			return replacement;
		}
		return current;
	}

	/** Called by the capture worker. Returns null when all buffers are in use. */
	Frame acquire(Pool target) {
		return target.free.poll();
	}

	/** Publishes a fully written frame, dropping an older frame if Minecraft has not consumed it. */
	void publish(Pool owner, Frame frame) {
		Frame old = owner.latest.getAndSet(frame);
		if (old != null) {
			owner.free.offer(old);
		}
	}

	/** Called by the render thread. The returned frame must be released after use. */
	Frame takeLatest() {
		return pool.latest.getAndSet(null);
	}

	void release(Frame frame) {
		frame.owner.free.offer(frame);
	}

	int freeBufferCount() {
		return pool.free.size();
	}

	boolean hasLatestFrame() {
		return pool.latest.get() != null;
	}

	static final class Pool {
		final int width;
		final int height;
		final ArrayBlockingQueue<Frame> free = new ArrayBlockingQueue<>(BUFFER_COUNT);
		final AtomicReference<Frame> latest = new AtomicReference<>();

		Pool(int width, int height) {
			this.width = width;
			this.height = height;
			int bytes = Math.multiplyExact(Math.multiplyExact(width, height), 4);
			for (int i = 0; i < BUFFER_COUNT; i++) {
				free.add(new Frame(this, width, height, ByteBuffer.allocateDirect(bytes)));
			}
		}
	}

	static final class Frame {
		final Pool owner;
		final int width;
		final int height;
		final ByteBuffer pixels;

		Frame(Pool owner, int width, int height, ByteBuffer pixels) {
			this.owner = owner;
			this.width = width;
			this.height = height;
			this.pixels = pixels;
		}
	}
}
