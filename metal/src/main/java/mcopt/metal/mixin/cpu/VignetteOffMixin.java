package mcopt.metal.mixin.cpu;

import net.minecraft.client.gui.Hud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** -Dmcopt.cpu.noVignette=true: Sodium's Vignette option off, the HUD's darkened screen edges aren't drawn (changes the picture). */
@Mixin(Hud.class)
abstract class VignetteOffMixin {
	@Inject(method = "extractVignette", at = @At("HEAD"), cancellable = true)
	private void mcopt$noVignette(CallbackInfo ci) {
		ci.cancel();
	}
}
