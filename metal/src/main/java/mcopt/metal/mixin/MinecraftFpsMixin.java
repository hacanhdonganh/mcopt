package mcopt.metal.mixin;

import mcopt.metal.FrameTimes;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Vanilla's fps counter turning over (once a second, in renderFrame): F3's percentiles are worked out again (FrameTimes). F3 extras, so require 0. */
@Mixin(Minecraft.class)
abstract class MinecraftFpsMixin {
	@Inject(method = "renderFrame", at = @At(value = "FIELD", target = "Lnet/minecraft/client/Minecraft;fps:I", opcode = org.objectweb.asm.Opcodes.PUTSTATIC, shift = At.Shift.AFTER), require = 0)
	private void mcopt$second(CallbackInfo ci) {
		FrameTimes.invalidate();
	}
}
