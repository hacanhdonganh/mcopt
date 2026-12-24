package mcopt.metal.own;

import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * -Dmcopt.own.mesh.leafCore=true: a leaf block with leaves on all six sides is core. Faces between two core blocks, and those looking
 * into the core, aren't meshed, and the core's own faces towards the leaves around it are meshed solid, as with fast leaves: the
 * core is closed on every side, whatever the angle. In a treetop its faces are each alpha-tested and drawn behind many others.
 * Not exact: where the holes of the leaves around the core line up, there is a leaf instead of what is behind the tree.
 */
final class OwnLeaves {
	private static final boolean ON = Boolean.getBoolean("mcopt.own.mesh.leafCore");
	/** What becomes of a face: vanilla's, meshed solid, not meshed. */
	static final int DRAWN = 0, SOLID = 1, HIDDEN = 2;
	/** All six sides HIDDEN, two bits a side. */
	static final int ALL_HIDDEN = 0b101010101010;
	private static final Direction[] DIRECTIONS = Direction.values();
	private static final ThreadLocal<OwnLeaves> LOCAL = ThreadLocal.withInitial(OwnLeaves::new);
	/** The section and the blocks touching it: a block farther out can change without this section being rebuilt. */
	private static final int S = 18;

	private boolean active, ready;
	private int minX, minY, minZ;
	/** A row of S blocks along x per y and z, bit x: which are leaves, and which of them are core. */
	private final int[] leaves = new int[S * S], core = new int[S * S];
	private final BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();

	private OwnLeaves() {
	}

	/** This thread's, for the section at origin. With cutoutLeaves off there is nothing to do: leaves are solid, their inner faces gone. */
	static OwnLeaves begin(boolean cutoutLeaves, BlockPos origin) {
		OwnLeaves l = LOCAL.get();
		l.active = ON && cutoutLeaves;
		l.ready = false;
		l.minX = origin.getX() - 1;
		l.minY = origin.getY() - 1;
		l.minZ = origin.getZ() - 1;
		return l;
	}

	/** This thread's, as the last begin left it. */
	static OwnLeaves current() {
		return LOCAL.get();
	}

	/** Two bits for each side (side(...) picks them) of the block at pos; 0 for anything but leaves. */
	int sides(BlockAndTintGetter level, BlockState state, BlockPos pos) {
		if (!this.active || !(state.getBlock() instanceof LeavesBlock)) return 0;
		if (!this.ready) this.findCore(level);
		int x = pos.getX() - this.minX, y = pos.getY() - this.minY, z = pos.getZ() - this.minZ;
		boolean core = this.core(x, y, z);
		int sides = 0;
		for (Direction d : DIRECTIONS) {
			boolean coreBeyond = this.core(x + d.getStepX(), y + d.getStepY(), z + d.getStepZ());
			sides |= (coreBeyond ? HIDDEN : core ? SOLID : DRAWN) << d.ordinal() * 2;
		}
		return sides;
	}

	static int side(int sides, Direction d) {
		return sides >> d.ordinal() * 2 & 3;
	}

	private boolean core(int x, int y, int z) {
		return (this.core[z * S + y] >> x & 1) != 0;
	}

	private void findCore(BlockAndTintGetter level) {
		this.ready = true;
		for (int z = 0; z < S; z++) {
			for (int y = 0; y < S; y++) {
				int row = 0;
				for (int x = 0; x < S; x++) {
					this.at.set(this.minX + x, this.minY + y, this.minZ + z);
					if (level.getBlockState(this.at).getBlock() instanceof LeavesBlock) row |= 1 << x;
				}
				this.leaves[z * S + y] = row;
			}
		}
		// The blocks outside the section are never core here, as not all their neighbours are known (the shifts clear the x ends): a
		// core block taken for an ordinary one only leaves in faces that weren't needed.
		int[] l = this.leaves;
		for (int z = 1; z < S - 1; z++) {
			for (int y = 1; y < S - 1; y++) {
				int i = z * S + y, row = l[i];
				this.core[i] = row & row << 1 & row >> 1 & l[i - 1] & l[i + 1] & l[i - S] & l[i + S];
			}
		}
	}
}
