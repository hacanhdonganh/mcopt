package mcopt.metal.mixin.cpu;

import com.mojang.blaze3d.vertex.CompactVectorArray;
import com.mojang.blaze3d.vertex.VertexSorting;
import java.util.Arrays;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * -Dmcopt.cpu.vertexSort=true: Sodium's immediate-mode translucent sort. VertexSorting.byDistance's sorter (translucent entity parts,
 * particles, every frame) fills each quad's distance, then IntArrays.mergeSort with a comparator, Floats.compare(dist[b], dist[a]):
 * farthest first, ties in index order. Here the same distances (the same DistanceFunction on the same points) become one long per
 * quad, the distance as an int ordered as Float.compare orders floats (NaN last, -0 before 0), inverted for farthest first, above
 * the index, and Arrays.sort sorts those primitives: the same order, ties included, without a comparator call per comparison.
 *
 * @relies com.mojang.blaze3d.vertex.VertexSorting.byDistance: the same order, ties included
 */
@Mixin(VertexSorting.class)
interface VertexSortMixin {
	@Inject(method = "lambda$byDistance$0", at = @At("HEAD"), cancellable = true)
	private static void mcopt$sort(VertexSorting.DistanceFunction function, CompactVectorArray points, CallbackInfoReturnable<int[]> cir) {
		int n = points.size();
		Vector3f scratch = new Vector3f();
		long[] keys = new long[n];
		for (int i = 0; i < n; i++) {
			float d = function.apply(points.get(i, scratch));
			int bits = Float.floatToIntBits(d);
			int ascending = bits ^ (bits >> 31 & 0x7FFFFFFF);  // signed-int order = Float.compare order
			keys[i] = (long) ~ascending << 32 | i;
		}
		Arrays.sort(keys);
		int[] order = new int[n];
		for (int i = 0; i < n; i++) order[i] = (int) keys[i];
		cir.setReturnValue(order);
	}
}
