package mcopt.metal.mixin.cpu;

import mcopt.metal.cpu.FluidCull;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * -Dmcopt.cpu.fluidCull=true: the top surface's occlusion test in FluidRenderer.tesselate (its second isFaceOccludedByNeighbor: DOWN,
 * then UP, then the sides) also counts a source's surface sealed under solid blocks as occluded (FluidCull). Vanilla's renderer and
 * mcopt's mesher both go through it.
 */
@Mixin(FluidRenderer.class)
abstract class FluidCullMixin {
	@Shadow
	private static boolean isFaceOccludedByNeighbor(Direction direction, float height, BlockState neighborState) {
		return false;
	}

	@Redirect(method = "tesselate", at = @At(value = "INVOKE", ordinal = 1,
		target = "Lnet/minecraft/client/renderer/block/FluidRenderer;isFaceOccludedByNeighbor(Lnet/minecraft/core/Direction;FLnet/minecraft/world/level/block/state/BlockState;)Z"))
	private boolean mcopt$topOccluded(Direction direction, float height, BlockState above, BlockAndTintGetter level, BlockPos pos, FluidRenderer.Output output,
		BlockState blockState, FluidState fluidState) {
		if (isFaceOccludedByNeighbor(direction, height, above)) return true;
		return fluidState.isSource() && FluidCull.hidden(level, pos, fluidState.getType(), above);
	}
}
