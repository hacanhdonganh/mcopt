package mcopt.metal.mixin;

import com.mojang.renderpearl.api.device.GpuBackend;
import mcopt.metal.MetalBackend;
import net.minecraft.client.PreferredGraphicsApi;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Metal is the only backend in every list: no OpenGL or Vulkan fallback. -Dmcopt.metal=false opts out (the game's own list). */
@Mixin(PreferredGraphicsApi.class)
abstract class PreferredGraphicsApiMixin {
	@Inject(method = "getBackendsToTry", at = @At("RETURN"), cancellable = true)
	private void mcopt$metalOnly(CallbackInfoReturnable<GpuBackend[]> cir) {
		if (!Boolean.parseBoolean(System.getProperty("mcopt.metal", "true"))) return;
		cir.setReturnValue(new GpuBackend[] { new MetalBackend() });
	}
}
