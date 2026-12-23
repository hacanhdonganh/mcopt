package mcopt.metal.mixin;

import mcopt.metal.FrameTimes;
import net.minecraft.client.gui.components.DebugScreenOverlay;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Record the durations that feed the frame-time entry on the debug overlay. */
@Mixin(DebugScreenOverlay.class)
abstract class DebugScreenOverlayMixin {
	@Inject(method = "logFrameDuration", at = @At("HEAD"), require = 0)
	private void mcopt$frame(long duration, CallbackInfo ci) {
		FrameTimes.frame(duration);
	}
}
