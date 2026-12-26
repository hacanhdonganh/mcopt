package mcopt.metal.cpu;

import com.mojang.blaze3d.vertex.PoseStack;
import java.nio.ByteOrder;
import java.util.Arrays;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.util.ARGB;
import org.joml.Math;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;

/**
 * -Dmcopt.cpu.cube=true: a model box (ModelPart.Cube) written into an ENTITY BufferBuilder at once: one reservation for its vertices
 * instead of one a vertex, each distinct corner transformed once, the normal encoded once a face, the colour, overlay and light once
 * a box. Bit-identical: the positions and normals come from vanilla's own JOML and PoseStack calls on the same values, the vertices
 * keep vanilla's order, and the builder ends as vanilla's addVertex calls leave it (only the format's padding byte, which vanilla
 * leaves as it was, becomes 0). Any other vertex consumer gets vanilla's addVertex calls (ModelCubeMixin).
 *
 * @relies net.minecraft.client.model.geom.ModelPart$Cube.compile: the same vertices in the same order
 * @relies com.mojang.blaze3d.vertex.BufferBuilder.addVertex: the bytes and state it leaves are written here at once
 */
public final class FastCube {
	private static final boolean USABLE = FastItems.usable() && ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;
	/** At most this many distinct corners (a box has 8). */
	private static final int CORNERS = 24;

	/** A BufferBuilder that takes whole boxes. */
	public interface Sink {
		/** The box's vertices reserved and written; false (nothing done) if this builder needs vanilla's calls. */
		boolean mcopt$cube(Shape shape, PoseStack.Pose pose, int lightCoords, int overlayCoords, int color);
	}

	/** Per-builder scratch (a builder is used by one thread at a time). */
	public static final class Scratch {
		final Vector3f v = new Vector3f();
		final long[] xy = new long[CORNERS], z = new long[CORNERS];
	}

	/** A box's fixed data: its distinct corners, each vertex's corner and uv, each face's normal and vertex count. */
	public static final class Shape {
		public final int vertices;
		public final float[] xyz;
		public final byte[] corner;
		final long[] uv;
		final float[] normals;
		final byte[] counts;

		public Shape(ModelPart.Polygon[] polygons) {
			int total = 0;
			for (ModelPart.Polygon p : polygons) total += p.vertices().length;
			float[] xyz = new float[total * 3];
			this.vertices = total;
			this.corner = new byte[total];
			this.uv = new long[total];
			this.normals = new float[polygons.length * 3];
			this.counts = new byte[polygons.length];
			int n = 0, k = 0;
			for (int f = 0; f < polygons.length; f++) {
				ModelPart.Polygon p = polygons[f];
				this.normals[f * 3] = p.normal().x();
				this.normals[f * 3 + 1] = p.normal().y();
				this.normals[f * 3 + 2] = p.normal().z();
				this.counts[f] = (byte) p.vertices().length;
				for (ModelPart.Vertex v : p.vertices()) {
					float x = v.worldX(), y = v.worldY(), z = v.worldZ();
					int found = 0;
					while (found < n && !(same(xyz[found * 3], x) && same(xyz[found * 3 + 1], y) && same(xyz[found * 3 + 2], z))) found++;
					if (found == n) {
						xyz[n * 3] = x;
						xyz[n * 3 + 1] = y;
						xyz[n++ * 3 + 2] = z;
					}
					this.uv[k] = pack(v.u(), v.v());
					this.corner[k++] = (byte) found;
				}
			}
			this.xyz = Arrays.copyOf(xyz, n * 3);
		}

		/** Few enough corners and vertices for the scratch arrays and the byte indices. */
		public boolean box() {
			return this.xyz.length <= CORNERS * 3 && this.vertices > 0 && this.vertices <= 127;
		}
	}

	private FastCube() {
	}

	public static boolean usable() {
		return USABLE;
	}

	private static boolean same(float a, float b) {
		return Float.floatToRawIntBits(a) == Float.floatToRawIntBits(b);
	}

	private static long pack(float a, float b) {
		return Float.floatToRawIntBits(a) & 0xFFFFFFFFL | (long) Float.floatToRawIntBits(b) << 32;
	}

	/** BufferBuilder.normalIntValue. */
	private static int normalByte(float c) {
		return (int) (java.lang.Math.clamp(c, -1.0F, 1.0F) * 127.0F) & 0xFF;
	}

	/** The box's vertices at p, 36 bytes each: position, colour, uv, overlay, light, three normal bytes and the padding byte. */
	public static void write(long p, Shape shape, PoseStack.Pose pose, int lightCoords, int overlayCoords, int color, Scratch s) {
		Vector3f v = s.v;
		long[] xy = s.xy, z = s.z, uv = shape.uv;
		float[] xyz = shape.xyz, normals = shape.normals;
		Matrix4f matrix = pose.pose();
		long rgba = (long) ARGB.toABGR(color) << 32, overlayLight = overlayCoords & 0xFFFFFFFFL | (long) lightCoords << 32;
		if ((matrix.properties() & (Matrix4fc.PROPERTY_IDENTITY | Matrix4fc.PROPERTY_TRANSLATION)) == 0) {
			// (Matrix4f.transformPosition's general case, the matrix read once for the box: the same fma chain on the same values)
			float m00 = matrix.m00(), m01 = matrix.m01(), m02 = matrix.m02(), m10 = matrix.m10(), m11 = matrix.m11(), m12 = matrix.m12();
			float m20 = matrix.m20(), m21 = matrix.m21(), m22 = matrix.m22(), m30 = matrix.m30(), m31 = matrix.m31(), m32 = matrix.m32();
			for (int c = 0, i = 0; c < xyz.length; c += 3, i++) {
				float px = xyz[c], py = xyz[c + 1], pz = xyz[c + 2];
				xy[i] = pack(Math.fma(m00, px, Math.fma(m10, py, Math.fma(m20, pz, m30))), Math.fma(m01, px, Math.fma(m11, py, Math.fma(m21, pz, m31))));
				z[i] = Float.floatToRawIntBits(Math.fma(m02, px, Math.fma(m12, py, Math.fma(m22, pz, m32)))) & 0xFFFFFFFFL | rgba;
			}
		} else {
			for (int c = 0, i = 0; c < xyz.length; c += 3, i++) {
				matrix.transformPosition(xyz[c], xyz[c + 1], xyz[c + 2], v);
				xy[i] = pack(v.x, v.y);
				z[i] = Float.floatToRawIntBits(v.z) & 0xFFFFFFFFL | rgba;
			}
		}
		byte[] corner = shape.corner, counts = shape.counts;
		int k = 0;
		for (int f = 0; f < counts.length; f++) {
			pose.transformNormal(normals[f * 3], normals[f * 3 + 1], normals[f * 3 + 2], v);
			int normal = normalByte(v.x) | normalByte(v.y) << 8 | normalByte(v.z) << 16;
			for (int end = k + counts[f]; k < end; k++, p += 36L) {
				int c = corner[k];
				RawMem.putLong(p, xy[c]);
				RawMem.putLong(p + 8L, z[c]);
				RawMem.putLong(p + 16L, uv[k]);
				RawMem.putLong(p + 24L, overlayLight);
				RawMem.putInt(p + 32L, normal);
			}
		}
	}
}
