package mcopt.metal.mixin.cpu;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.SheetedDecalTextureGenerator;
import com.mojang.blaze3d.vertex.VertexConsumer;
import mcopt.metal.cpu.DecalVertex;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * -Dmcopt.cpu.decal=true: the block-breaking overlay's whole-vertex addVertex (DecalVertex). Only onto a plain BufferBuilder, whose own
 * addVertex writes what the per-element calls would (any other delegate might care about the calls' order: vanilla's default).
 */
@Mixin(SheetedDecalTextureGenerator.class)
abstract class DecalVertexMixin implements VertexConsumer {
	@Shadow @Final private VertexConsumer delegate;
	@Shadow @Final private Matrix4f cameraInversePose;
	@Shadow @Final private Matrix3f normalInversePose;
	@Shadow @Final private float textureScale;
	@Shadow @Final private Vector3f worldPos;
	@Shadow @Final private Vector3f normal;
	@Shadow private float x;
	@Shadow private float y;
	@Shadow private float z;

	@Override
	public void addVertex(float x, float y, float z, int color, float u, float v, int overlayCoords, int lightCoords, float nx, float ny, float nz) {
		if (this.delegate.getClass() != BufferBuilder.class) {
			VertexConsumer.super.addVertex(x, y, z, color, u, v, overlayCoords, lightCoords, nx, ny, nz);
			return;
		}
		// (vanilla's addVertex(x, y, z) keeps the position for setNormal)
		this.x = x;
		this.y = y;
		this.z = z;
		DecalVertex.vertex(this.delegate, this.cameraInversePose, this.normalInversePose, this.textureScale, this.worldPos, this.normal, x, y, z, overlayCoords,
			lightCoords, nx, ny, nz);
	}
}
