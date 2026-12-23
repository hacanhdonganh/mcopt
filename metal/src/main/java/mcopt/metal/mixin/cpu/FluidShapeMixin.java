package mcopt.metal.mixin.cpu;

import mcopt.metal.cpu.FluidShape;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * -Dmcopt.cpu.fluidShape=true: the four corner heights of FluidRenderer.tesselate (its calculateAverageHeight calls: the fluid's own
 * height, the z side's, the x side's, the diagonal block) from FluidShape. Vanilla's renderer and mcopt's mesher both go through it.
 */
@Mixin(FluidRenderer.class)
abstract class FluidShapeMixin {
	@Redirect(method = "tesselate", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/renderer/block/FluidRenderer;calculateAverageHeight(Lnet/minecraft/client/renderer/block/BlockAndTintGetter;Lnet/minecraft/world/level/material/Fluid;FFFLnet/minecraft/core/BlockPos;)F"))
	private float mcopt$corner(FluidRenderer self, BlockAndTintGetter level, Fluid fluid, float own, float hZ, float hX, BlockPos diag, BlockAndTintGetter level2,
		BlockPos pos, FluidRenderer.Output output, BlockState blockState, FluidState fluidState) {
		return FluidShape.corner(level, pos, blockState, fluid, own, hZ, hX, diag);
	}
}
