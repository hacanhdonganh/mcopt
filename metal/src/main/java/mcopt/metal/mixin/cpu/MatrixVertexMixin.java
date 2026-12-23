package mcopt.metal.mixin.cpu;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.SheetedDecalTextureGenerator;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.SpriteCoordinateExpander;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * -Dmcopt.cpu.matrixVertex=true: Sodium's matrix-stack vertex path. VertexConsumer's default addVertex(Matrix4fc, x, y, z) and
 * setNormal(Pose, x, y, z) each make a new Vector3f for the transformed value, for every vertex and normal of every entity, item and
 * block entity drawn. The three VertexConsumers 26.3 has get their own versions, the same JOML calls into a vector kept per
 * consumer (a consumer is used by one thread at a time), then the same addVertex(x, y, z) / setNormal(x, y, z): bit-identical.
 */
@Mixin({BufferBuilder.class, SpriteCoordinateExpander.class, SheetedDecalTextureGenerator.class})
abstract class MatrixVertexMixin implements VertexConsumer {
	@Unique
	private final Vector3f mcopt$pos = new Vector3f();
	@Unique
	private final Vector3f mcopt$normal = new Vector3f();

	@Override
	public VertexConsumer addVertex(Matrix4fc pose, float x, float y, float z) {
		Vector3f v = pose.transformPosition(x, y, z, this.mcopt$pos);
		return this.addVertex(v.x(), v.y(), v.z());
	}

	@Override
	public VertexConsumer setNormal(PoseStack.Pose pose, float x, float y, float z) {
		Vector3f n = pose.transformNormal(x, y, z, this.mcopt$normal);
		return this.setNormal(n.x(), n.y(), n.z());
	}
}
