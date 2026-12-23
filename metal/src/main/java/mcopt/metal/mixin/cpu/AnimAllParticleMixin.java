package mcopt.metal.mixin.cpu;

import mcopt.metal.cpu.AnimAll;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** -Dmcopt.cpu.animAll: a particle drawn with its sprite counts it as shown. */
@Mixin(SingleQuadParticle.class)
abstract class AnimAllParticleMixin {
	@Shadow
	protected TextureAtlasSprite sprite;

	@Inject(method = "extract", at = @At("HEAD"))
	private void mcopt$allShown(QuadParticleRenderState state, Camera camera, float partialTickTime, CallbackInfo ci) {
		AnimAll.shown(this.sprite);
	}
}
