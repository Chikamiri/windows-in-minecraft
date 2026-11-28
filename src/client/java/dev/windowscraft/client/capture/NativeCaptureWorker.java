package dev.windowscraft.client.capture;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Serializes all native capture calls on one daemon thread. The capture sessions
 * share a D3D11 immediate context, so they must not be polled concurrently.
 */
public final class NativeCaptureWorker {
	private static volatile Thread workerThread;
	private static final ScheduledExecutorService EXECUTOR = Executors.newSingleThreadScheduledExecutor(task -> {
		Thread thread = new Thread(task, "WindowsCraft capture");
		thread.setDaemon(true);
		workerThread = thread;
		return thread;
	});

	private NativeCaptureWorker() {
	}

	public static <T> T call(Callable<T> task) throws Exception {
		if (Thread.currentThread() == workerThread) {
			return task.call();
		}
		try {
			return EXECUTOR.submit(task).get();
		} catch (ExecutionException e) {
			Throwable cause = e.getCause();
			if (cause instanceof Exception exception) {
				throw exception;
			}
			if (cause instanceof Error error) {
				throw error;
			}
			throw new RuntimeException(cause);
		}
	}

	public static ScheduledFuture<?> scheduleWithFixedDelay(Runnable task, long delayMillis) {
		return EXECUTOR.scheduleWithFixedDelay(task, 0, delayMillis, TimeUnit.MILLISECONDS);
	}

	public static <T> Future<T> submit(Callable<T> task) {
		return EXECUTOR.submit(task);
	}

	/** Releases the shared D3D device after all backends have closed their sessions. */
	public static void shutdownNative() {
		try {
			call(() -> {
				NativeCapture.shutdown();
				return null;
			});
		} catch (RuntimeException | Error e) {
			throw e;
		} catch (Exception e) {
			throw new IllegalStateException("Could not shut down native capture", e);
		}
	}
}
