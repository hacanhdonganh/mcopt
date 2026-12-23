package mcopt.metal.mixin.cpu;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import mcopt.metal.cpu.FastCube;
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
 * polygon vertices, as Sodium's entity renderer does, and an ENTITY BufferBuilder takes the whole box at once (FastCube). For any
 * other consumer the vertices go out in vanilla's order with vanilla's normals, UVs, colour, light and overlay: the same
 * Matrix4f.transformPosition call on the same corner values gives the same floats, so the output is bit-identical.
 */
@Mixin(ModelPart.Cube.class)
abstract class ModelCubeMixin {
	@Unique
	private static final ThreadLocal<float[]> MCOPT$SCRATCH = ThreadLocal.withInitial(() -> new float[72]);

	@Shadow
	@Final
	public ModelPart.Polygon[] polygons;

	/** The box's fixed data, built on first use (final fields: safe to publish across threads). */
	@Unique
	private FastCube.Shape mcopt$shape;

	@Inject(method = "compile", at = @At("HEAD"), cancellable = true)
	private void mcopt$compile(PoseStack.Pose pose, VertexConsumer builder, int lightCoords, int overlayCoords, int color, CallbackInfo ci) {
		FastCube.Shape shape = this.mcopt$shape;
		if (shape == null) this.mcopt$shape = shape = new FastCube.Shape(this.polygons);
		if (!shape.box()) return; // (not a box; vanilla's loop)
		if (builder instanceof FastCube.Sink sink && sink.mcopt$cube(shape, pose, lightCoords, overlayCoords, color)) {
			ci.cancel();
			return;
		}
		float[] xyz = shape.xyz;
		byte[] index = shape.corner;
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
