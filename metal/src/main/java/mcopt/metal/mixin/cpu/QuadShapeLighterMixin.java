package mcopt.metal.mixin.cpu;

import mcopt.metal.cpu.QuadShape;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockModelLighter;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

/**
 * -Dmcopt.cpu.quadShape=true: vanilla's prepareQuadShape from the quad's own bounds and flags (QuadShape). An overwrite: it runs for every
 * quad of every block vanilla meshes, so no CallbackInfo; no mod tested hooks it.
 */
@Mixin(BlockModelLighter.class)
abstract class QuadShapeLighterMixin {
	@Shadow private boolean faceCubic;
	@Shadow private boolean facePartial;
	@Shadow @Final private float[] faceShape;

	/**
	 * @author mcopt
	 * @reason the quad's bounds and flags worked out once (QuadShape); same faceShape, facePartial, faceCubic
	 */
	@Overwrite
	private void prepareQuadShape(BlockAndTintGetter level, BlockState state, BlockPos pos, BakedQuad quad, boolean ambientOcclusion) {
		QuadShape.Holder shape = (QuadShape.Holder) (Object) quad;
		if ((shape.mcopt$shapeFlags() & QuadShape.LATER) != 0) shape.mcopt$workOut();
		if (ambientOcclusion) {
			// SizeInfo: DOWN 0, UP 1, NORTH 2, SOUTH 3, WEST 4, EAST 5, FLIP_DOWN 6 ... FLIP_EAST 11
			float minX = shape.mcopt$minX(), minY = shape.mcopt$minY(), minZ = shape.mcopt$minZ();
			float maxX = shape.mcopt$maxX(), maxY = shape.mcopt$maxY(), maxZ = shape.mcopt$maxZ();
			float[] s = this.faceShape;
			s[4] = minX;
			s[5] = maxX;
			s[0] = minY;
			s[1] = maxY;
			s[2] = minZ;
			s[3] = maxZ;
			s[10] = 1.0F - minX;
			s[11] = 1.0F - maxX;
			s[6] = 1.0F - minY;
			s[7] = 1.0F - maxY;
			s[8] = 1.0F - minZ;
			s[9] = 1.0F - maxZ;
		}
		int flags = shape.mcopt$shapeFlags();
		this.facePartial = (flags & QuadShape.PARTIAL) != 0;
		this.faceCubic = (flags & QuadShape.FLAT) != 0 && ((flags & QuadShape.BOUNDARY) != 0 || state.isCollisionShapeFullBlock(level, pos));
	}
}
