package mcopt.metal.mixin.cpu;

import net.minecraft.core.Direction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * -Dmcopt.cpu.direction=true: Sodium's Direction.getApproximateNearest. 26.4 walks the six directions (DOWN, UP, NORTH, SOUTH, WEST,
 * EAST), each a dot product through Vec3i getters, keeping the first strictly larger than the last best (from NORTH and negative infinity:
 * a zero vector gives DOWN; 26.3 began at Float.MIN_VALUE and gave NORTH). For finite x, y, z those dot products are exactly -y, y, -z, z,
 * -x, x, so the same comparisons in the same order give the same answer, ties included; any non-finite input takes vanilla's loop.
 */
@Mixin(Direction.class)
abstract class DirectionNearestMixin {
	@Inject(method = "getApproximateNearest(FFF)Lnet/minecraft/core/Direction;", at = @At("HEAD"), cancellable = true)
	private static void mcopt$nearest(float x, float y, float z, CallbackInfoReturnable<Direction> cir) {
		if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) return;
		Direction best = Direction.NORTH;
		float max = Float.NEGATIVE_INFINITY;
		if (-y > max) { max = -y; best = Direction.DOWN; }
		if (y > max) { max = y; best = Direction.UP; }
		if (-z > max) { max = -z; best = Direction.NORTH; }
		if (z > max) { max = z; best = Direction.SOUTH; }
		if (-x > max) { max = -x; best = Direction.WEST; }
		if (x > max) { best = Direction.EAST; }
		cir.setReturnValue(best);
	}
}
