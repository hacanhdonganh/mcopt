package mcopt.metal.mixin;

import com.mojang.blaze3d.platform.FramerateLimitTracker;
import mcopt.metal.FrameWait;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** With vsync on, the wait for the display comes before the mouse is read instead of after; see mc_vsync_wait. */
@Mixin(Minecraft.class)
abstract class VsyncWaitMixin {
	@Shadow
	public abstract FramerateLimitTracker getFramerateLimitTracker();

	@Inject(method = "run", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/RenderSystem;pollEvents(Lcom/mojang/blaze3d/platform/SDLEventHandler;)V"))
	private void mcopt$waitBeforePoll(CallbackInfo ci) {
		FrameWait.beforePoll(this.getFramerateLimitTracker().getFramerateLimit());
	}
}
