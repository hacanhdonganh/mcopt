package mcopt.metal.mixin;

import mcopt.metal.RawMouse;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** -Dmcopt.mouse.raw: the motion the camera turns by comes from RawMouse. */
@Mixin(MouseHandler.class)
abstract class RawMouseMixin {
	@Shadow
	private double accumulatedDX;
	@Shadow
	private double accumulatedDY;
	@Shadow
	private boolean mouseGrabbed;

	@Inject(method = "handleAccumulatedMovement", at = @At("HEAD"))
	private void mcopt$rawMotion(CallbackInfo ci) {
		if (!RawMouse.ENABLED) return;
		if (this.mouseGrabbed) RawMouse.moved(this.accumulatedDX, this.accumulatedDY); // what onMove added up since the last frame
		RawMouse.frame(this.mouseGrabbed);
		if (!this.mouseGrabbed) return;
		this.accumulatedDX = RawMouse.dx();
		this.accumulatedDY = RawMouse.dy();
	}
}
