package mcopt.metal.mixin.cpu;

import mcopt.metal.cpu.ParticleMove;
import net.minecraft.client.particle.ParticleEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** -Dmcopt.cpu.particleMove=true: the time in which ParticleMove may remember its answers. */
@Mixin(ParticleEngine.class)
abstract class ParticleMoveTickMixin {
	@Inject(method = "tick", at = @At("HEAD"))
	private void mcopt$begin(CallbackInfo ci) {
		ParticleMove.tick(true);
	}

	@Inject(method = "tick", at = @At("RETURN"))
	private void mcopt$end(CallbackInfo ci) {
		ParticleMove.tick(false);
	}
}
