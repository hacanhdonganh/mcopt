package mcopt.metal.cpu;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.nio.ByteOrder;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.util.ARGB;
import net.minecraft.core.Direction;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/**
 * -Dmcopt.cpu.items=true: BufferBuilder.putBakedQuad (items in hand, dropped and in frames, block models carried by entities) into
 * the BLOCK and ENTITY formats reserves the quad's four vertices at once and writes them in place, as Sodium's item path does. 26.3's
 * BufferBuilder already writes these a whole vertex at a time (its own addVertex fast path), so what goes is the per-vertex reservation
 * and state checks, the per-vertex normal encoding and the Vector3f a vertex: a standalone check against 26.3's own code measured ~30 ns
 * a quad down to ~28.6 (~4%; the rest is the transforms themselves, which bit-identical output has to keep).
 *
 * <p>Bit-identical: the positions and normal come from the same JOML and PoseStack calls on the same values (only the scratch vectors are
 * reused), each byte vanilla writes is written with vanilla's encoding at its offset (ENTITY's fourth normal byte, padding, untouched as
 * vanilla leaves it), and the builder's vertex count and last-vertex pointer end as vanilla's four addVertex calls leave them (that path
 * doesn't touch the missing-element mask). Any other format, a line topology, a builder no longer building or within four vertices of its
 * limit takes vanilla's default (which then fails or goes on exactly as before). A mod hooking BufferBuilder.addVertex no longer sees
 * these quads' vertices (none of the mods tested hooks it); turn this off if one needs to.
 *
 * @relies com.mojang.blaze3d.vertex.VertexConsumer.putBakedQuad: mcopt's vertex writers leave the same bytes and state
 * @relies com.mojang.blaze3d.vertex.BufferBuilder.putNormals: mcopt's vertex writers leave the same bytes and state
 * @relies com.mojang.blaze3d.vertex.BufferBuilder.putPackedUv: mcopt's vertex writers leave the same bytes and state
 * @relies com.mojang.blaze3d.vertex.BufferBuilder.putRgba: mcopt's vertex writers leave the same bytes and state
 * @relies com.mojang.blaze3d.vertex.BufferBuilder.putVec3f: mcopt's vertex writers leave the same bytes and state
 * @relies com.mojang.blaze3d.vertex.BufferBuilder.normalIntValue: mcopt's vertex writers leave the same bytes and state
 * @relies com.mojang.blaze3d.vertex.BufferBuilder.uvShort: mcopt's vertex writers leave the same bytes and state
 * @relies com.mojang.blaze3d.vertex.BufferBuilder.beginVertex: mcopt's vertex writers leave the same bytes and state
 * @relies com.mojang.blaze3d.vertex.BufferBuilder.endLastVertex: mcopt's vertex writers leave the same bytes and state
 * @relies com.mojang.blaze3d.vertex.QuadInstance.getColor: what a quad's vertex is coloured and lit with
 * @relies com.mojang.blaze3d.vertex.QuadInstance.getLightCoordsWithEmission: what a quad's vertex is coloured and lit with
 */
public final class FastItems {
	private static final String PROP = System.getProperty("mcopt.cpu.items", "");
	public static final boolean ON = PROP.equals("true");
	private static final boolean LITTLE_ENDIAN = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;
	/** ENTITY and BLOCK laid out as BufferBuilder's own whole-vertex addVertex writes them (checked against the formats). */
	private static final boolean USABLE;

	static {
		VertexFormat e = DefaultVertexFormat.ENTITY, b = DefaultVertexFormat.BLOCK;
		USABLE = e.getVertexSize() == 36 && e.getElement("Position").offset() == 0 && e.getElement("Color").offset() == 12 && e.getElement("UV0").offset() == 16
			&& e.getElement("UV1").offset() == 24 && e.getElement("UV2").offset() == 28 && e.getElement("Normal").offset() == 32
			&& b.getVertexSize() == 28 && b.getElement("Position").offset() == 0 && b.getElement("Color").offset() == 12 && b.getElement("UV0").offset() == 16
			&& b.getElement("UV2").offset() == 24;
		if (ON && (mcopt.metal.Log.ON || !USABLE)) System.out.println("mcopt-cpu items: " + (USABLE ? "on" : "off (unexpected ENTITY / BLOCK vertex format)"));
	}

	/** ENTITY_GLINT_SPECIAL (26.4: enchanted compasses and clocks, one draw with the glint's own uv) laid out as glintQuad writes it. */
	private static final boolean GLINT_USABLE;

	static {
		VertexFormat g = DefaultVertexFormat.ENTITY_GLINT_SPECIAL;
		GLINT_USABLE = g.getVertexSize() == 44 && g.getElement("Position").offset() == 0 && g.getElement("Color").offset() == 12 && g.getElement("UV0").offset() == 16
			&& g.getElement("UV1").offset() == 24 && g.getElement("UV2").offset() == 28 && g.getElement("UV3").offset() == 32 && g.getElement("Normal").offset() == 40;
	}

	public static boolean glintUsable(VertexFormat format) {
		return GLINT_USABLE && format == DefaultVertexFormat.ENTITY_GLINT_SPECIAL;
	}

	/** Whether the fast path may run at all (the formats are laid out as written here). */
	public static boolean usable() {
		return USABLE;
	}

	/** Per-builder scratch (a builder is used by one thread at a time). */
	public static final class Scratch {
		final Vector3f pos = new Vector3f(), normal = new Vector3f();
		// glintQuad: the last decal pose and its inverses (every quad of an item has the same one; vanilla inverts both per quad)
		private final Vector3f decal = new Vector3f();
		private final Matrix4f decalPose = new Matrix4f(), decalInverse = new Matrix4f();
		private final Matrix3f decalNormal = new Matrix3f(), decalNormalInverse = new Matrix3f();
		private boolean decalKnown;

		private void decal(PoseStack.Pose pose) {
			Matrix4f m = pose.pose();
			Matrix3f n = pose.normal();
			if (this.decalKnown && m.properties() == this.decalPose.properties() && m.equals(this.decalPose) && n.equals(this.decalNormal)) return;
			this.decalPose.set(m);
			this.decalNormal.set(n);
			this.decalInverse.set(m).invert();
			this.decalNormalInverse.set(n).invert();
			this.decalKnown = true;
		}
	}

	private FastItems() {
	}

	/** BufferBuilder.putRgba. */
	private static void putRgba(long p, int argb) {
		int abgr = ARGB.toABGR(argb);
		RawMem.putInt(p, LITTLE_ENDIAN ? abgr : Integer.reverseBytes(abgr));
	}

	/** BufferBuilder.putPackedUv. */
	private static void putPackedUv(long p, int packedUv) {
		if (LITTLE_ENDIAN) {
			RawMem.putInt(p, packedUv);
		} else {
			RawMem.putShort(p, (short) (packedUv & 65535));
			RawMem.putShort(p + 2L, (short) (packedUv >> 16 & 65535));
		}
	}

	/** BufferBuilder.normalIntValue. */
	private static byte normalIntValue(float c) {
		return (byte) ((int) (Math.clamp(c, -1.0F, 1.0F) * 127.0F) & 0xFF);
	}

	/**
	 * VertexConsumer.putBakedQuad's four vertices at p, as BufferBuilder's whole-vertex addVertex writes them: ENTITY (36 bytes: position,
	 * colour, uv, overlay, light, three normal bytes) or BLOCK (28: position, colour, uv, light).
	 */
	public static void quad(long p, boolean entity, PoseStack.Pose pose, BakedQuad quad, QuadInstance instance, Scratch s) {
		Vector3fc normalVec = quad.direction().getUnitVec3f();
		Matrix4f matrix = pose.pose();
		Vector3f normal = pose.transformNormal(normalVec, s.normal);
		int lightEmission = quad.materialInfo().lightEmission();
		int overlay = instance.overlayCoords();
		byte nx = normalIntValue(normal.x()), ny = normalIntValue(normal.y()), nz = normalIntValue(normal.z());
		int size = entity ? 36 : 28;
		for (int vertex = 0; vertex < 4; vertex++, p += size) {
			Vector3fc position = quad.position(vertex);
			long packedUv = quad.packedUV(vertex);
			int vertexColor = net.minecraft.util.ARGB.scaleRGB(instance.getColor(), instance.getBrightness(vertex));
			int light = instance.getLightCoordsWithEmission(vertex, lightEmission);
			Vector3f pos = matrix.transformPosition(position, s.pos);
			RawMem.putFloat(p, pos.x());
			RawMem.putFloat(p + 4L, pos.y());
			RawMem.putFloat(p + 8L, pos.z());
			putRgba(p + 12L, vertexColor);
			RawMem.putFloat(p + 16L, UVPair.unpackU(packedUv));
			RawMem.putFloat(p + 20L, UVPair.unpackV(packedUv));
			if (entity) {
				putPackedUv(p + 24L, overlay);
				putPackedUv(p + 28L, light);
				RawMem.putByte(p + 32L, nx);
				RawMem.putByte(p + 33L, ny);
				RawMem.putByte(p + 34L, nz);
			} else {
				putPackedUv(p + 24L, light);
			}
		}
	}

	/**
	 * VertexConsumer.putBakedQuadWithGlint's four vertices at p (ENTITY_GLINT_SPECIAL, 44 bytes: position, colour, uv, overlay, light, glint uv,
	 * three normal bytes). The glint uv is SheetedDecalTextureGenerator.setSheetedDecalUv's: the same JOML calls on the same values, with the
	 * inverses kept between quads and the face direction (it depends on the normal only) found once a quad.
	 */
	public static void glintQuad(long p, PoseStack.Pose pose, BakedQuad quad, QuadInstance instance, PoseStack.Pose decalPose, Scratch s) {
		Matrix4f matrix = pose.pose();
		Vector3f normal = pose.transformNormal(quad.direction().getUnitVec3f(), s.normal);
		int lightEmission = quad.materialInfo().lightEmission();
		int overlay = instance.overlayCoords();
		byte nx = normalIntValue(normal.x()), ny = normalIntValue(normal.y()), nz = normalIntValue(normal.z());
		s.decal(decalPose);
		Vector3f decal = s.decalNormalInverse.transform(normal.x(), normal.y(), normal.z(), s.decal);
		var rotation = Direction.getApproximateNearest(decal.x(), decal.y(), decal.z()).getRotation();
		for (int vertex = 0; vertex < 4; vertex++, p += 44L) {
			long packedUv = quad.packedUV(vertex);
			Vector3f pos = matrix.transformPosition(quad.position(vertex), s.pos);
			RawMem.putFloat(p, pos.x());
			RawMem.putFloat(p + 4L, pos.y());
			RawMem.putFloat(p + 8L, pos.z());
			putRgba(p + 12L, ARGB.scaleRGB(instance.getColor(), instance.getBrightness(vertex)));
			RawMem.putFloat(p + 16L, UVPair.unpackU(packedUv));
			RawMem.putFloat(p + 20L, UVPair.unpackV(packedUv));
			putPackedUv(p + 24L, overlay);
			putPackedUv(p + 28L, instance.getLightCoordsWithEmission(vertex, lightEmission));
			s.decalInverse.transformPosition(pos.x, pos.y, pos.z, decal);
			decal.rotateY((float) Math.PI).rotateX((float) (-Math.PI / 2)).rotate(rotation);
			RawMem.putFloat(p + 32L, -decal.x() * 0.0078125F);
			RawMem.putFloat(p + 36L, -decal.y() * 0.0078125F);
			RawMem.putByte(p + 40L, nx);
			RawMem.putByte(p + 41L, ny);
			RawMem.putByte(p + 42L, nz);
		}
	}
}
