package mcopt.metal.cpu;

import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * -Dmcopt.cpu.fluidShape=true: Sodium's Fluid Shaping, "Alternative" (off by default, as Sodium's). 26.3's FluidRenderer gives each
 * corner of a fluid's top the weighted average of the heights around it (its own, the two side neighbours', and the diagonal one when a
 * side holds fluid: calculateAverageHeight), whether or not the fluid reaches them: next to a waterlogged block whose side is solid
 * (stairs, slabs, walls) the surface bends to fluid it doesn't touch, or ignores the diagonal it does. Here a side neighbour counts only
 * if the side between it and this block lets fluid through (neither block's face on that side covers it, vanilla's own occlusion test
 * at full height), and the diagonal only if it is reached through such a side and then the neighbour's side towards it; a side reached
 * only round the diagonal counts too. Where every side is open (no waterlogged shapes about) the samples, their weights and the order
 * they are added in are vanilla's: the same heights. Looks only; the fluid's physics are untouched.
 *
 * @relies net.minecraft.client.renderer.block.FluidRenderer.calculateAverageHeight: the same samples, weights and order here
 * @relies net.minecraft.client.renderer.block.FluidRenderer.addWeightedHeight: the same samples, weights and order here
 * @relies net.minecraft.client.renderer.block.FluidRenderer.getHeight: the same samples, weights and order here
 */
public final class FluidShape {
	private FluidShape() {
	}

	/**
	 * The height of the corner of the fluid at pos (in state) between its z side (hZ, the neighbour's vanilla height) and its x side (hX),
	 * whose diagonal block is diag; own: its own height. As calculateAverageHeight, with the reach above.
	 */
	public static float corner(BlockAndTintGetter level, BlockPos pos, BlockState state, Fluid fluid, float own, float hZ, float hX, BlockPos diag) {
		Direction dz = diag.getZ() < pos.getZ() ? Direction.NORTH : Direction.SOUTH, dx = diag.getX() > pos.getX() ? Direction.EAST : Direction.WEST;
		BlockPos zPos = pos.relative(dz), xPos = pos.relative(dx);
		BlockState zState = level.getBlockState(zPos), xState = level.getBlockState(xPos);
		boolean openZ = open(state, zState, dz), openX = open(state, xState, dx);
		float sZ = openZ ? hZ : -1.0F, sX = openX ? hX : -1.0F;
		if (sX >= 1.0F || sZ >= 1.0F) return 1.0F;
		float[] sum = new float[2];
		boolean diagOpen = false;
		if (sX > 0.0F || sZ > 0.0F) {
			boolean zToDiag = open(zState, level.getBlockState(diag), dx), xToDiag = open(xState, level.getBlockState(diag), dz);
			diagOpen = zToDiag && xToDiag;
			if (openZ && zToDiag || openX && xToDiag) {
				float d = height(level, fluid, diag);
				if (d >= 1.0F) return 1.0F;
				add(sum, d);
			}
		}
		add(sum, own);
		if (openX || openZ && diagOpen) add(sum, hX);
		if (openZ || openX && diagOpen) add(sum, hZ);
		return sum[0] / sum[1];
	}

	/** Whether fluid passes from a block in from to the block to beyond its side d: neither one's face on that side covers it. */
	private static boolean open(BlockState from, BlockState to, Direction d) {
		return !covers(d.getOpposite(), from) && !covers(d, to);
	}

	/** FluidRenderer.isFaceOccludedByState(d, 1, state): the face state turns towards a full-height fluid coming from direction d covers it. */
	private static boolean covers(Direction d, BlockState state) {
		VoxelShape face = state.getFaceOcclusionShape(d.getOpposite());
		if (face == Shapes.empty()) return false;
		if (face == Shapes.block()) return true;
		return Shapes.blockOccludes(Shapes.box(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), face, d);
	}

	/** FluidRenderer.getHeight: 1 under more of it, its own height, 0 for an empty non-solid block, -1 for a solid one. */
	private static float height(BlockAndTintGetter level, Fluid fluid, BlockPos pos) {
		BlockState state = level.getBlockState(pos);
		FluidState fluidState = state.getFluidState();
		if (fluidState.is(fluid)) {
			return level.getBlockState(pos.above()).getFluidState().is(fluid) ? 1.0F : fluidState.getOwnHeight();
		}
		return !state.isSolid() ? 0.0F : -1.0F;
	}

	/** FluidRenderer.addWeightedHeight. */
	private static void add(float[] sum, float h) {
		if (h >= 0.8F) {
			sum[0] += h * 10.0F;
			sum[1] += 10.0F;
		} else if (h >= 0.0F) {
			sum[0] += h;
			sum[1]++;
		}
	}
}
