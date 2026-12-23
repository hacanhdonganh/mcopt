package mcopt.metal.mixin.cpu;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.model.geom.ModelPart;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * -Dmcopt.cpu.cube=true: ModelPart.Cube.compile transforms each distinct corner once (a box has 8) instead of each of its 24
 * polygon vertices, as Sodium's entity renderer does. The same Matrix4f.transformPosition call on the same corner values gives the
 * same floats, and the vertices go out in vanilla's order with vanilla's normals, UVs, colour, light and overlay: the output is
 * bit-identical.
 */
@Mixin(ModelPart.Cube.class)
abstract class ModelCubeMixin {
	@Unique
	private static final ThreadLocal<float[]> MCOPT$SCRATCH = ThreadLocal.withInitial(() -> new float[72]);

	@Shadow
	@Final
	public ModelPart.Polygon[] polygons;

	/** The distinct corners and each polygon vertex's corner, built on first use (final fields: safe to publish across threads). */
	@Unique
	private Corners mcopt$corners;

	@Unique
	private record Corners(float[] xyz, byte[] index) {
		static Corners of(ModelPart.Polygon[] polygons) {
			int total = 0;
			for (ModelPart.Polygon p : polygons) total += p.vertices().length;
			float[] xyz = new float[total * 3];
			byte[] index = new byte[total];
			int n = 0, k = 0;
			for (ModelPart.Polygon p : polygons) {
				for (ModelPart.Vertex v : p.vertices()) {
					float x = v.worldX(), y = v.worldY(), z = v.worldZ();
					int found = -1;
					for (int c = 0; c < n; c++) {
						if (Float.floatToRawIntBits(xyz[c * 3]) == Float.floatToRawIntBits(x) && Float.floatToRawIntBits(xyz[c * 3 + 1]) == Float.floatToRawIntBits(y)
							&& Float.floatToRawIntBits(xyz[c * 3 + 2]) == Float.floatToRawIntBits(z)) {
							found = c;
							break;
						}
					}
					if (found < 0) {
						found = n++;
						xyz[found * 3] = x;
						xyz[found * 3 + 1] = y;
						xyz[found * 3 + 2] = z;
					}
					index[k++] = (byte) found;
				}
			}
			return new Corners(java.util.Arrays.copyOf(xyz, n * 3), index);
		}
	}

	@Inject(method = "compile", at = @At("HEAD"), cancellable = true)
	private void mcopt$compile(PoseStack.Pose pose, VertexConsumer builder, int lightCoords, int overlayCoords, int color, CallbackInfo ci) {
		Corners corners = this.mcopt$corners;
		if (corners == null) this.mcopt$corners = corners = Corners.of(this.polygons);
		float[] xyz = corners.xyz;
		if (xyz.length > 72) return; // (more than 24 distinct corners: not a box; vanilla's loop)
		byte[] index = corners.index;
		Matrix4f matrix = pose.pose();
		Vector3f v = new Vector3f();
		float[] t = MCOPT$SCRATCH.get();
		for (int c = 0; c < xyz.length; c += 3) {
			matrix.transformPosition(xyz[c], xyz[c + 1], xyz[c + 2], v);
			t[c] = v.x();
			t[c + 1] = v.y();
			t[c + 2] = v.z();
		}
		int k = 0;
		for (ModelPart.Polygon polygon : this.polygons) {
			Vector3f normal = pose.transformNormal(polygon.normal(), v);
			float nx = normal.x(), ny = normal.y(), nz = normal.z();
			for (ModelPart.Vertex vertex : polygon.vertices()) {
				int c = index[k++] * 3;
				builder.addVertex(t[c], t[c + 1], t[c + 2], color, vertex.u(), vertex.v(), overlayCoords, lightCoords, nx, ny, nz);
			}
		}
		ci.cancel();
	}
}
