package dev.windowscraft.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.windowscraft.WindowsCraft;
import dev.windowscraft.client.capture.NativeCaptureWorker;
import dev.windowscraft.client.gui.AppLauncherScreen;
import dev.windowscraft.client.window.WindowManager;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;

/**
 * Client entrypoint. Wires keybinds, render events and cleanup.
 *
 * V opens the launcher. X closes the window under the crosshair.
 */
public final class WindowsCraftClient implements ClientModInitializer {
	private static KeyMapping launcherKey;
	private static KeyMapping closeKey;

	@Override
	public void onInitializeClient() {
		System.setProperty("windowscraft.configDir", net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().toString());
		String category = "key.categories." + WindowsCraft.MOD_ID;
		launcherKey = KeyBindingHelper.registerKeyBinding(new KeyMapping("key." + WindowsCraft.MOD_ID + ".launcher", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_V, category));
		closeKey = KeyBindingHelper.registerKeyBinding(new KeyMapping("key." + WindowsCraft.MOD_ID + ".close", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_X, category));

		ClientTickEvents.END_CLIENT_TICK.register(WindowsCraftClient::onClientTick);
		WorldRenderEvents.START.register((context) -> WindowManager.get().refresh());
		WorldRenderEvents.AFTER_ENTITIES.register((context) -> WindowManager.get().render(context.matrixStack(), context.camera().getPosition()));
		ClientPlayConnectionEvents.DISCONNECT.register((listener, minecraft) ->
				minecraft.execute(() -> WindowManager.get().clear()));
		ClientLifecycleEvents.CLIENT_STOPPING.register((client) -> {
			// Sessions close first, then the shared D3D device is released.
			WindowManager.get().clear();
			// NativeCapture.shutdown();
			NativeCaptureWorker.shutdownNative();
		});
	}

	private static void onClientTick(Minecraft minecraft) {
		while (launcherKey.consumeClick()) {
			if (minecraft.player != null && minecraft.screen == null) {
				minecraft.setScreen(new AppLauncherScreen());
			}
		}

		while (closeKey.consumeClick()) {
			if (minecraft.player != null && minecraft.screen == null) {
				WindowManager.get().closeHovered(minecraft);
			}
		}
	}
}
