package mcopt.metal.cpu;

/**
 * -Dmcopt.cpu.quadShape=true: Sodium's BakedQuad flags (its BakedQuadMixin works out each quad's flags once, when the quad is made).
 * 26.3's BlockModelLighter.prepareQuadShape, and mcopt's mesher after it, walk a quad's four corners for its bounds and test them against
 * the block's faces for every quad of every block meshed. All of that depends on the quad alone, so here it is worked out once in the
 * BakedQuad constructor (QuadShapeBakedQuadMixin): the six bounds (same Math.min / Math.max from the same start values, corners in the
 * same order) and flags for vanilla's facePartial and the quad's half of faceCubic. Only faceCubic's isCollisionShapeFullBlock, which
 * depends on the block, stays per block, asked exactly when vanilla asks it. Same faceShape, facePartial and faceCubic.
 *
 * @relies net.minecraft.client.renderer.block.BlockModelLighter.prepareQuadShape: its bounds and flags are worked out here, once a quad
 */
public final class QuadShape {
	public static final boolean ON = Boolean.getBoolean("mcopt.cpu.quadShape");
	/** vanilla's facePartial */
	public static final int PARTIAL = 1;
	/** the quad is flat across its facing axis (faceCubic's first test) */
	public static final int FLAT = 2;
	/** ... and lies on the block face it faces (faceCubic true without asking the block) */
	public static final int BOUNDARY = 4;
	/** not worked out yet (a fluid's quad): call mcopt$workOut first */
	public static final int LATER = 8;

	/** BakedQuad, through QuadShapeBakedQuadMixin. */
	public interface Holder {
		void mcopt$workOut();

		float mcopt$minX();

		float mcopt$minY();

		float mcopt$minZ();

		float mcopt$maxX();

		float mcopt$maxY();

		float mcopt$maxZ();

		int mcopt$shapeFlags();
	}

	private QuadShape() {
	}

	/** The flags of a quad facing direction d (ordinal: DOWN 0, UP 1, NORTH 2, SOUTH 3, WEST 4, EAST 5) with these bounds. */
	public static int flags(int d, float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
		boolean partial = switch (d) {
			case 0, 1 -> minX >= 1.0E-4F || minZ >= 1.0E-4F || maxX <= 0.9999F || maxZ <= 0.9999F;
			case 2, 3 -> minX >= 1.0E-4F || minY >= 1.0E-4F || maxX <= 0.9999F || maxY <= 0.9999F;
			default -> minY >= 1.0E-4F || minZ >= 1.0E-4F || maxY <= 0.9999F || maxZ <= 0.9999F;
		};
		boolean flat, boundary;
		switch (d) {
			case 0 -> {
				flat = minY == maxY;
				boundary = minY < 1.0E-4F;
			}
			case 1 -> {
				flat = minY == maxY;
				boundary = maxY > 0.9999F;
			}
			case 2 -> {
				flat = minZ == maxZ;
				boundary = minZ < 1.0E-4F;
			}
			case 3 -> {
				flat = minZ == maxZ;
				boundary = maxZ > 0.9999F;
			}
			case 4 -> {
				flat = minX == maxX;
				boundary = minX < 1.0E-4F;
			}
			default -> {
				flat = minX == maxX;
				boundary = maxX > 0.9999F;
			}
		}
		return (partial ? PARTIAL : 0) | (flat ? FLAT : 0) | (boundary ? BOUNDARY : 0);
	}
}
