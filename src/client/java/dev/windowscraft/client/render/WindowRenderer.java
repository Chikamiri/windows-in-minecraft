package dev.windowscraft.client.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/** Draws each captured window as a textured front and dark back face. */
public final class WindowRenderer {
	private WindowRenderer() { }

	public static void render(PoseStack poseStack, WindowTexture texture, Vec3 origin,
			Vec3 spanX, Vec3 spanY, Vec3 normal) {
		if (texture.getId() < 0) return;
		PoseStack.Pose pose = poseStack.last();
		Matrix4f matrix = pose.pose();
		Tesselator tesselator = Tesselator.getInstance();

		RenderSystem.enableDepthTest();
		RenderSystem.depthMask(true);
		RenderSystem.disableCull();
		RenderSystem.enableBlend();
		RenderSystem.defaultBlendFunc();
		RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);

		RenderSystem.setShader(GameRenderer::getPositionTexShader);
		// BufferUploader applies the shader before drawing; register the dynamic ID
		// with RenderSystem so ShaderInstance.apply binds this panel texture, not
		// whichever vanilla atlas was registered most recently.
		RenderSystem.setShaderTexture(0, texture.getId());
		BufferBuilder front = tesselator.getBuilder();
		front.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
		addTexturedQuad(front, matrix, origin, spanX, spanY);
		BufferUploader.drawWithShader(front.end());

		Vec3 backOrigin = origin.subtract(normal.scale(0.002));
		RenderSystem.setShader(GameRenderer::getPositionColorShader);
		BufferBuilder back = tesselator.getBuilder();
		back.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
		addBackQuad(back, matrix, backOrigin, spanX, spanY);
		BufferUploader.drawWithShader(back.end());

		RenderSystem.enableCull();
		RenderSystem.enableBlend();
		RenderSystem.depthMask(true);
	}

	private static void addTexturedQuad(BufferBuilder builder, Matrix4f matrix, Vec3 origin, Vec3 spanX, Vec3 spanY) {
		Vec3 topLeft = origin;
		Vec3 bottomLeft = topLeft.add(spanY);
		Vec3 bottomRight = bottomLeft.add(spanX);
		Vec3 topRight = topLeft.add(spanX);
		vertexUv(builder, matrix, topLeft, 0.0F, 0.0F);
		vertexUv(builder, matrix, bottomLeft, 0.0F, 1.0F);
		vertexUv(builder, matrix, bottomRight, 1.0F, 1.0F);
		vertexUv(builder, matrix, topRight, 1.0F, 0.0F);
	}

	private static void vertexUv(BufferBuilder builder, Matrix4f matrix, Vec3 point, float u, float v) {
		builder.vertex(matrix, (float) point.x, (float) point.y, (float) point.z).uv(u, v).endVertex();
	}

	private static void addBackQuad(BufferBuilder builder, Matrix4f matrix, Vec3 origin, Vec3 spanX, Vec3 spanY) {
		Vec3 topLeft = origin;
		Vec3 bottomLeft = topLeft.add(spanY);
		Vec3 bottomRight = bottomLeft.add(spanX);
		Vec3 topRight = topLeft.add(spanX);
		vertexColor(builder, matrix, topRight);
		vertexColor(builder, matrix, bottomRight);
		vertexColor(builder, matrix, bottomLeft);
		vertexColor(builder, matrix, topLeft);
	}

	private static void vertexColor(BufferBuilder builder, Matrix4f matrix, Vec3 point) {
		builder.vertex(matrix, (float) point.x, (float) point.y, (float) point.z)
				.color(32, 32, 32, 255).endVertex();
	}
}
