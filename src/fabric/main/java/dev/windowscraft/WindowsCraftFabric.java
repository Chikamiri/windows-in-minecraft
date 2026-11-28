package dev.windowscraft;

import net.fabricmc.api.ModInitializer;

public final class WindowsCraftFabric implements ModInitializer {
	@Override
	public void onInitialize() {
		WindowsCraft.LOGGER.info("WindowsCraft loaded");
	}
}
