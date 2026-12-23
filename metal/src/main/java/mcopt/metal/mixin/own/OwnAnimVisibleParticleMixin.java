package mcopt.metal.mixin.own;

import mcopt.metal.own.AnimVisible;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** -Dmcopt.own.int.animVisible: a particle drawn with a blocks atlas sprite (a block's breaking particles) counts it as shown. */
@Mixin(SingleQuadParticle.class)
abstract class OwnAnimVisibleParticleMixin {
	@Shadow
	protected TextureAtlasSprite sprite;

	@Inject(method = "extract", at = @At("HEAD"))
	private void mcopt$shown(QuadParticleRenderState state, Camera camera, float partialTickTime, CallbackInfo ci) {
		AnimVisible.shown(this.sprite);
	}
}
