package mcoptbench.mixin;

import mcoptbench.Bench;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The benchmark's two hooks: a frame begins, a client tick ends. */
@Mixin(Minecraft.class)
abstract class MinecraftMixin {
	@Inject(method = "renderFrame", at = @At("HEAD"))
	private void bench$frame(CallbackInfo ci) {
		Bench.frame();
	}

	@Inject(method = "tick", at = @At("RETURN"))
	private void bench$tick(CallbackInfo ci) {
		Bench.tick((Minecraft) (Object) this);
	}
}
