package dev.windowscraft.client.capture;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.loader.api.FabricLoader;

/** Persistent transfer choice. GPU interop is experimental and falls back per-window. */
public enum CaptureTransferMode {
	CPU,
	GPU_INTEROP;

	private static final Path CONFIG = FabricLoader.getInstance().getConfigDir().resolve("windowscraft.properties");
	private static volatile CaptureTransferMode current = load();

	public static CaptureTransferMode current() {
		return current;
	}

	public static synchronized CaptureTransferMode cycle() {
		current = current == CPU ? GPU_INTEROP : CPU;
		try {
			Files.createDirectories(CONFIG.getParent());
			Files.writeString(CONFIG, "capture-transfer=" + current.name() + System.lineSeparator());
		} catch (IOException e) {
			throw new IllegalStateException("Could not save WindowsCraft settings", e);
		}
		return current;
	}

	private static CaptureTransferMode load() {
		try {
			if (Files.exists(CONFIG)) {
				for (String line : Files.readAllLines(CONFIG)) {
					String value = line.trim();
					if (value.startsWith("capture-transfer=")) {
						return value.substring("capture-transfer=".length()).equalsIgnoreCase("GPU_INTEROP")
								? GPU_INTEROP : CPU;
					}
				}
			}
		} catch (IOException ignored) {
		}
		return CPU;
	}
}
