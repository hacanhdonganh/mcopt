package mcopt.metal.mixin.cpu;

import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.feature.ShadowFeatureRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * -Dmcopt.cpu.shadows=true: Sodium's entity shadow path. ShadowFeatureRenderer.shadowVertex transforms each shadow corner into a new
 * Vector3f before the one-call addVertex; here the same transformPosition goes into a vector kept per thread and the same addVertex
 * follows (light 15728880, no overlay, normal up, as vanilla's constants): bit-identical.
 *
 * @relies net.minecraft.client.renderer.feature.ShadowFeatureRenderer.shadowVertex: the same corners
 */
@Mixin(ShadowFeatureRenderer.class)
abstract class ShadowVertexMixin {
	@Unique
	private static final ThreadLocal<Vector3f> MCOPT$POS = ThreadLocal.withInitial(Vector3f::new);

	@Inject(method = "shadowVertex", at = @At("HEAD"), cancellable = true)
	private static void mcopt$vertex(Matrix4fc pose, VertexConsumer buffer, int color, float x, float y, float z, float u, float v, CallbackInfo ci) {
		Vector3f p = pose.transformPosition(x, y, z, MCOPT$POS.get());
		buffer.addVertex(p.x(), p.y(), p.z(), color, u, v, OverlayTexture.NO_OVERLAY, 15728880, 0.0F, 1.0F, 0.0F);
		ci.cancel();
	}
}
