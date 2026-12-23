package mcopt.metal.mixin.cpu;

import com.mojang.blaze3d.vertex.CompactVectorArray;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexSorting;
import java.nio.ByteBuffer;
import net.minecraft.client.renderer.StagedVertexBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * -Dmcopt.cpu.entitySort=true: Sodium's Entity Sorting option (closest point). The translucent quads of entities, items and particles
 * drawn through StagedVertexBuffer are sorted by a point per quad; 26.3 takes the middle of its first diagonal (MeshData.
 * decodeQuadCentroids), so a large quad behind a small one can sort in front of it. For draws sorted by distance to the camera
 * (VertexSorting.DISTANCE_TO_ORIGIN: camera-relative positions) each quad's point is instead its corner nearest the camera (the first
 * of equally near ones); other sortings (the GUI's orthographic z) keep vanilla's. Changes the picture: switchable.
 */
@Mixin(StagedVertexBuffer.class)
abstract class EntitySortMixin {
	@Unique
	private static final ThreadLocal<boolean[]> MCOPT$CLOSEST = ThreadLocal.withInitial(() -> new boolean[1]);

	@Inject(method = "decodeSortingPoints", at = @At("HEAD"))
	private static void mcopt$which(StagedVertexBuffer.Draw draw, CallbackInfoReturnable<CompactVectorArray> cir) {
		MCOPT$CLOSEST.get()[0] = ((EntitySortDrawAccess) draw).mcopt$quadSorting() == VertexSorting.DISTANCE_TO_ORIGIN;
	}

	@Redirect(method = "decodeSortingPoints", at = @At(value = "INVOKE",
		target = "Lcom/mojang/blaze3d/vertex/MeshData;decodeQuadCentroids(Ljava/nio/ByteBuffer;ILcom/mojang/blaze3d/vertex/VertexFormat;Lcom/mojang/blaze3d/vertex/CompactVectorArray;I)V"))
	private static void mcopt$points(ByteBuffer buffer, int vertexCount, VertexFormat format, CompactVectorArray out, int start) {
		if (!MCOPT$CLOSEST.get()[0] || format.getElement("Position") == null) {
			MeshData.decodeQuadCentroids(buffer, vertexCount, format, out, start);
			return;
		}
		int base = buffer.position() + format.getElement("Position").offset(), stride = format.getVertexSize(), quads = vertexCount / 4;
		for (int q = 0; q < quads; q++) {
			int at = base + q * 4 * stride;
			float bx = 0, by = 0, bz = 0, best = Float.POSITIVE_INFINITY;
			for (int v = 0; v < 4; v++, at += stride) {
				float x = buffer.getFloat(at), y = buffer.getFloat(at + 4), z = buffer.getFloat(at + 8);
				float d = x * x + y * y + z * z;
				if (d < best) {
					best = d;
					bx = x;
					by = y;
					bz = z;
				}
			}
			out.set(start + q, bx, by, bz);
		}
	}
}
