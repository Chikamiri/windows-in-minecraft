package dev.windowscraft.client.mixin;

import dev.windowscraft.client.window.WindowManager;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Gives the panel close shortcut priority over creative-mode's X action. */
@Mixin(KeyboardHandler.class)
public final class KeyboardHandlerMixin {
	@Inject(method = "keyPress", at = @At("HEAD"), cancellable = true)
	private void windowscraft$closePanelBeforeVanilla(long window, int key, int scanCode,
			int action, int modifiers, CallbackInfo callback) {
		if (key != GLFW.GLFW_KEY_X || action != GLFW.GLFW_PRESS) {
			return;
		}

		Minecraft minecraft = Minecraft.getInstance();
		if (WindowManager.get().closeHovered(minecraft)) {
			callback.cancel();
		}
	}
}
