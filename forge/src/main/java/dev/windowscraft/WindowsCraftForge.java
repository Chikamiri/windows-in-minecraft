package dev.windowscraft;

import dev.windowscraft.forge.WindowsCraftForgeClient;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.common.Mod;

@Mod(WindowsCraft.MOD_ID)
public final class WindowsCraftForge {
	public WindowsCraftForge() {
		WindowsCraft.LOGGER.info("WindowsCraft Forge loaded");
		DistExecutor.safeRunWhenOn(Dist.CLIENT, () -> WindowsCraftForgeClient::new);
	}
}
