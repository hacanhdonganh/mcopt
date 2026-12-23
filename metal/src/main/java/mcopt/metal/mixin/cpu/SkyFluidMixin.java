package mcopt.metal.mixin.cpu;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.level.material.FogType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * -Dmcopt.cpu.skyFluid=true (on in the indie profile, as in Sodium; not vanilla's picture): with the camera in a fluid the sky isn't drawn.
 * 26.3 already leaves it out in lava and powder snow (LevelRenderer.addSkyPass) and under Blindness or Darkness (doesMobEffectBlockSky,
 * read nowhere else); this adds water, where vanilla still draws the sky disc, which its fog hides, and the sun, moon and stars, which it
 * doesn't: with this they aren't seen from under water. Saves the sky pass while submerged, a few draws.
 */
@Mixin(Camera.class)
abstract class SkyFluidMixin {
	@Shadow
	public abstract FogType getFogType();

	@Inject(method = "extractRenderState", at = @At("TAIL"))
	private void mcopt$noSkyInFluid(CameraRenderState cameraState, DeltaTracker deltaTracker, CallbackInfo ci) {
		// (Sodium's condition, on its branch: a living camera entity, any fluid fog)
		if (cameraState.entityRenderState.isLiving && this.getFogType() != FogType.NONE) cameraState.entityRenderState.doesMobEffectBlockSky = true;
	}
}
