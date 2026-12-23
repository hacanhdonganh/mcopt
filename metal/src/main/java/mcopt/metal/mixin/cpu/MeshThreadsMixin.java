package mcopt.metal.mixin.cpu;

import mcopt.metal.cpu.MeshThreads;
import net.minecraft.TracingExecutor;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** -Dmcopt.cpu.meshThreads (MeshThreads): the section render dispatcher is made with the mesher pool, not Util.backgroundExecutor(). */
@Mixin(LevelRenderer.class)
abstract class MeshThreadsMixin {
	@Redirect(method = "invalidateCompiledGeometry", at = @At(value = "INVOKE", target = "Lnet/minecraft/util/Util;backgroundExecutor()Lnet/minecraft/TracingExecutor;"))
	private TracingExecutor mcopt$meshers() {
		return MeshThreads.executor();
	}
}
