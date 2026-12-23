package mcopt.metal.cpu;

import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;

/**
 * -Dmcopt.cpu.fluidCull=true: Sodium's Fluid Culling, "Optimized" (its default; its DefaultFluidRenderer's up-face exposure search).
 * A source block's top surface sits below the block's top (8/9 of a block for water), so 26.3 draws it (and its underside, by
 * shouldRenderBackwardUpFace) even under a solid block: the whole ceiling of a flooded cave or ruin, and the water under every solid
 * block in an ocean monument, gets a surface nobody can see but through the thin gap under the ceiling. Here, when the block above is
 * solid, the surface is searched sideways over the cells within two blocks (25 cells) that carry it on: sources of the same fluid with a
 * solid block above. It is drawn if any reached cell opens it: a cell that isn't solid and isn't that fluid's source (the surface ends
 * there and can be seen into from the side), or a source cell whose block above is neither solid nor that fluid's source (open above).
 * Otherwise it is left out, front and underside.
 *
 * <p>Not vanilla's picture (switchable on the video screen, as Sodium's option): where a sealed surface reaches open water more than two
 * blocks away, its edge can show a gap at a very shallow angle through that opening.
 */
public final class FluidCull {
	public static final boolean ON = Boolean.getBoolean("mcopt.cpu.fluidCull");
	/** Cells searched: within this many blocks of the source, either way along x and z. */
	private static final int R = 2, W = 2 * R + 1;
	private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

	private static final class Scratch {
		final BlockPos.MutableBlockPos cell = new BlockPos.MutableBlockPos();
		final int[] stack = new int[W * W];
	}

	private FluidCull() {
	}

	/**
	 * Whether the top surface of the source of fluid at pos, which 26.3 is about to draw under above, can't be seen. above: the block over
	 * pos (FluidRenderer.tesselate's own lookup).
	 */
	public static boolean hidden(BlockAndTintGetter level, BlockPos pos, Fluid fluid, BlockState above) {
		// the usual case, open water: nothing to search
		boolean aboveSource = above.getFluidState().isSourceOfType(fluid);
		if (!aboveSource && !above.isSolidRender()) return false;
		if (aboveSource) return true;  // (covered by more of it: never asked, 26.3 doesn't draw that top)
		Scratch s = SCRATCH.get();
		int[] stack = s.stack;
		int top = 0;
		long visited = 1L << index(0, 0);
		stack[top++] = index(0, 0);
		int x0 = pos.getX(), y0 = pos.getY(), z0 = pos.getZ();
		while (top > 0) {
			int c = stack[--top];
			int cx = c % W - R, cz = c / W - R;
			for (int k = 0; k < 4; k++) {
				int nx = cx + (k == 0 ? 1 : k == 1 ? -1 : 0), nz = cz + (k == 2 ? 1 : k == 3 ? -1 : 0);
				if (nx < -R || nx > R || nz < -R || nz > R) continue;
				int i = index(nx, nz);
				if ((visited & 1L << i) != 0) continue;
				visited |= 1L << i;
				BlockState state = level.getBlockState(s.cell.set(x0 + nx, y0, z0 + nz));
				if (state.isSolidRender()) continue;
				if (!state.getFluidState().isSourceOfType(fluid)) return false;  // the surface ends here: seen from the side
				BlockState up = level.getBlockState(s.cell.set(x0 + nx, y0 + 1, z0 + nz));
				if (up.getFluidState().isSourceOfType(fluid)) continue;  // deeper here: this surface doesn't go on
				if (!up.isSolidRender()) return false;  // open above
				stack[top++] = i;  // under a solid block too: the surface goes on
			}
		}
		return true;
	}

	private static int index(int x, int z) {
		return (z + R) * W + (x + R);
	}
}
