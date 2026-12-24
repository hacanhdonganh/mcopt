package mcopt.metal.mixin.indigo;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * Better smooth lighting with Fabric API: its Indigo renderer meshes every block then (ours goes through it), and its default
 * ambient occlusion mode, hybrid, lights vanilla's blocks as vanilla does, so a dirt path's top, set 1/16 into its block, is lit
 * among the grass blocks around it and comes out dark along its edges. Indigo's enhanced mode blends a face set into its block
 * between its own layer and the next one out by its depth (what OwnBlockRenderer.AO_INSET does without Fabric API). This makes
 * enhanced Indigo's default; a mode set in config/fabric/indigo-renderer.properties other than hybrid is kept.
 */
@Pseudo
@Mixin(targets = "net.fabricmc.fabric.impl.client.indigo.Indigo")
abstract class IndigoAoMixin {
	@ModifyArg(method = "<clinit>", at = @At(value = "INVOKE",
		target = "Lnet/fabricmc/fabric/impl/client/indigo/Indigo;asEnum(Ljava/lang/String;Ljava/lang/Enum;)Ljava/lang/Enum;"), index = 0)
	private static String mcopt$enhancedAo(String mode) {
		String use = mode == null || mode.isEmpty() || mode.equalsIgnoreCase("hybrid") ? "enhanced" : mode;
		if (mcopt.metal.Log.ON) System.out.println("[mcopt] better smooth lighting: Indigo ambient occlusion " + use);
		return use;
	}
}
