package dev.windowscraft.forge;

import com.mojang.blaze3d.platform.InputConstants;
import dev.windowscraft.WindowsCraft;
import dev.windowscraft.client.capture.NativeCaptureWorker;
import dev.windowscraft.client.gui.AppLauncherScreen;
import dev.windowscraft.client.window.WindowManager;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.GameShuttingDownEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.lwjgl.glfw.GLFW;

/** Forge event and client lifecycle adapter for the shared Wincraft implementation. */
public final class WindowsCraftForgeClient {
	private static KeyMapping launcherKey;
	private static KeyMapping closeKey;

	public WindowsCraftForgeClient() {
		System.setProperty("windowscraft.configDir", net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get().toString());
		FMLJavaModLoadingContext.get().getModEventBus().addListener(this::registerKeys);
		MinecraftForge.EVENT_BUS.register(this);
	}

	private void registerKeys(RegisterKeyMappingsEvent event) {
		String category = "key.categories." + WindowsCraft.MOD_ID;
		launcherKey = new KeyMapping("key." + WindowsCraft.MOD_ID + ".launcher", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_V, category);
		closeKey = new KeyMapping("key." + WindowsCraft.MOD_ID + ".close", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_X, category);
		event.register(launcherKey);
		event.register(closeKey);
	}

	@SubscribeEvent
	public void onClientTick(TickEvent.ClientTickEvent event) {
		if (event.phase != TickEvent.Phase.END || launcherKey == null) return;
		Minecraft minecraft = Minecraft.getInstance();
		while (launcherKey.consumeClick()) {
			if (minecraft.player != null && minecraft.screen == null) minecraft.setScreen(new AppLauncherScreen());
		}
		while (closeKey.consumeClick()) {
			if (minecraft.player != null && minecraft.screen == null) WindowManager.get().closeHovered(minecraft);
		}
	}

	@SubscribeEvent
	public void onWorldRender(RenderLevelStageEvent event) {
		if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_ENTITIES) {
			WindowManager manager = WindowManager.get();
			manager.refresh();
			manager.render(event.getPoseStack(), event.getCamera().getPosition());
		}
	}

	@SubscribeEvent
	public void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
		WindowManager.get().clear();
	}

	@SubscribeEvent
	public void onGameShuttingDown(GameShuttingDownEvent event) {
		WindowManager.get().clear();
		NativeCaptureWorker.shutdownNative();
	}
}
