package dev.windowscraft.client.mixin;

import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.textures.TextureFormat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Lets a GL memory-object texture participate in Minecraft's texture-view pipeline. */
@Mixin(GlTexture.class)
public interface IGlTextureMixin {
	@Invoker("<init>")
	static GlTexture windowscraft$create(int usage, String label, TextureFormat format,
			int width, int height, int depthOrLayers, int mipLevels, int glId) {
		throw new AssertionError();
	}
}
