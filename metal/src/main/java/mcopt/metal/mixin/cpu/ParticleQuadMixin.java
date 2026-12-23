package mcopt.metal.mixin.cpu;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexConsumer;
import mcopt.metal.cpu.FastParticles;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** -Dmcopt.cpu.particles=true: a particle's quad written straight into its BufferBuilder (FastParticles), as Sodium does. */
@Mixin(QuadParticleRenderState.class)
abstract class ParticleQuadMixin {
	@Shadow
	protected abstract void renderRotatedQuad(VertexConsumer builder, float x, float y, float z, float xRot, float yRot, float zRot, float wRot,
		float scale, float u0, float u1, float v0, float v1, int color, int lightCoords);

	@Inject(method = "renderRotatedQuad", at = @At("HEAD"), cancellable = true)
	private void mcopt$fast(VertexConsumer builder, float x, float y, float z, float xRot, float yRot, float zRot, float wRot, float scale, float u0,
		float u1, float v0, float v1, int color, int lightCoords, CallbackInfo ci) {
		if (!(builder instanceof FastParticles.Sink sink)) return;
		long p = sink.mcopt$particle(x, y, z, xRot, yRot, zRot, wRot, scale, u0, u1, v0, v1, color, lightCoords);
		if (p == -1L) return;
		ci.cancel();
	}
}
