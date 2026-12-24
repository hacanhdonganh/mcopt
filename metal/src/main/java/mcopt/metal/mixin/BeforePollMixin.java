package mcopt.metal.mixin;

import com.mojang.blaze3d.platform.FramerateLimitTracker;
import mcopt.metal.FrameWait;
import mcopt.metal.RawMouse;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Right before a frame reads its input: with vsync on, the wait for the display (mc_vsync_wait), so that the input is new; with
 * -Dmcopt.mouse.raw, macOS's mouse moves are dropped (mc_mouse_drop).
 */
@Mixin(Minecraft.class)
abstract class BeforePollMixin {
	@Shadow
	public abstract FramerateLimitTracker getFramerateLimitTracker();

	@Inject(method = "run", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/RenderSystem;pollEvents(Lcom/mojang/blaze3d/platform/SDLEventHandler;)V"))
	private void mcopt$waitBeforePoll(CallbackInfo ci) {
		FrameWait.beforePoll(this.getFramerateLimitTracker().getFramerateLimit());
		if (RawMouse.ENABLED) RawMouse.beforePoll();
	}
}
