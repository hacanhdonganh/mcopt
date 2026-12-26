package mcopt.metal.cpu;

import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * -Dmcopt.cpu.decal=true: Sodium's vertex pass-through for the block-breaking overlay (its SheetedDecalTextureGenerator mixin; its
 * SpriteCoordinateExpander one has no counterpart to write, 26.3's already hands whole vertices on). 26.3's SheetedDecalTextureGenerator
 * has no whole-vertex addVertex, so every crumbling vertex (a block being broken: its baked quads; a block entity being broken: its model
 * cubes, through SpriteCoordinateExpander first) takes VertexConsumer's default: six calls on the decal, each forwarded to the
 * BufferBuilder's per-element path, the texture coordinates worked out in setNormal. Here the same JOML calls on the same values work them
 * out (into the decal's own vectors, which end as vanilla leaves them) and the BufferBuilder gets one whole vertex (crumbling is BLOCK: its
 * own one-call path). Same bytes: colour -1, the decal's coordinates, light; overlay and normal, not in BLOCK, dropped as before.
 *
 * @relies com.mojang.blaze3d.vertex.SheetedDecalTextureGenerator.addVertex: the decal's coordinates are worked out the same way here
 * @relies com.mojang.blaze3d.vertex.SheetedDecalTextureGenerator.setUv: the decal's coordinates are worked out the same way here
 * @relies com.mojang.blaze3d.vertex.SheetedDecalTextureGenerator.setNormal: the decal's coordinates are worked out the same way here
 * @relies com.mojang.blaze3d.vertex.SheetedDecalTextureGenerator.setSheetedDecalUv: the decal's coordinates are worked out the same way here
 * @relies com.mojang.blaze3d.vertex.SheetedDecalTextureGenerator.setColor: the decal's coordinates are worked out the same way here
 * @relies com.mojang.blaze3d.vertex.SheetedDecalTextureGenerator.setUv2: the decal's coordinates are worked out the same way here
 */
public final class DecalVertex {
	private DecalVertex() {
	}

	/** SheetedDecalTextureGenerator's vertex at (x, y, z) with normal (nx, ny, nz), as one addVertex on its delegate. */
	public static void vertex(VertexConsumer delegate, Matrix4f cameraInversePose, Matrix3f normalInversePose, float textureScale, Vector3f worldPos,
		Vector3f normal, float x, float y, float z, int overlayCoords, int lightCoords, float nx, float ny, float nz) {
		Vector3f n = normalInversePose.transform(nx, ny, nz, normal);
		Direction direction = Direction.getApproximateNearest(n.x(), n.y(), n.z());
		Vector3f w = cameraInversePose.transformPosition(x, y, z, worldPos);
		w.rotateY(Mth.PI);
		w.rotateX(-Mth.HALF_PI);
		w.rotate(direction.getRotation());
		delegate.addVertex(x, y, z, -1, -w.x() * textureScale, -w.y() * textureScale, overlayCoords, lightCoords, nx, ny, nz);
	}
}
