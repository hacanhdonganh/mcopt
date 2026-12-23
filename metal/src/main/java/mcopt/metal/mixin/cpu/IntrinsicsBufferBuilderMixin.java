package mcopt.metal.mixin.cpu;

import com.mojang.blaze3d.vertex.BufferBuilder;
import mcopt.metal.cpu.RawMem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** -Dmcopt.cpu.intrinsics=true: every element BufferBuilder writes goes through RawMem (Sodium's buffer_builder.intrinsics). */
@Mixin(BufferBuilder.class)
abstract class IntrinsicsBufferBuilderMixin {
	@Redirect(method = "*", at = @At(value = "INVOKE", target = "Lorg/lwjgl/system/MemoryUtil;memPutByte(JB)V"))
	private static void mcopt$putByte(long p, byte v) {
		RawMem.putByte(p, v);
	}

	@Redirect(method = "*", at = @At(value = "INVOKE", target = "Lorg/lwjgl/system/MemoryUtil;memPutShort(JS)V"))
	private static void mcopt$putShort(long p, short v) {
		RawMem.putShort(p, v);
	}

	@Redirect(method = "*", at = @At(value = "INVOKE", target = "Lorg/lwjgl/system/MemoryUtil;memPutInt(JI)V"))
	private static void mcopt$putInt(long p, int v) {
		RawMem.putInt(p, v);
	}

	@Redirect(method = "*", at = @At(value = "INVOKE", target = "Lorg/lwjgl/system/MemoryUtil;memPutFloat(JF)V"))
	private static void mcopt$putFloat(long p, float v) {
		RawMem.putFloat(p, v);
	}
}
