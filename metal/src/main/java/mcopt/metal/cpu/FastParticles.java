package mcopt.metal.cpu;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.nio.ByteOrder;
import net.minecraft.util.ARGB;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * -Dmcopt.cpu.particles=true: a particle's quad (QuadParticleRenderState.renderRotatedQuad) written straight into its PARTICLE
 * BufferBuilder, as Sodium's particle path does: vanilla's four addVertex.setUv.setColor.setLight chains (each call finding its element
 * in the format's mask) and its five vector allocations become one reservation of the four vertices and direct writes (a standalone
 * check against 26.3's own code: ~26 ns a particle down to ~14).
 *
 * <p>Bit-identical: the positions come from the same JOML calls on the same values (only the scratch vector and quaternion are reused),
 * each byte vanilla writes is written with vanilla's encoding at its offset, and the builder's vertex count, last-vertex pointer and
 * missing-element mask end as vanilla's calls leave them. A builder of another format, with a line topology, no longer building, or
 * within four vertices of its limit takes vanilla's path (which then fails or goes on exactly as before). Items' quads:
 * FastItems.
 *
 * @relies net.minecraft.client.renderer.state.level.QuadParticleRenderState.renderRotatedQuad: the same vertices are written here
 * @relies net.minecraft.client.renderer.state.level.QuadParticleRenderState.renderVertex: the same vertices are written here
 */
public final class FastParticles {
	private static final String PROP = System.getProperty("mcopt.cpu.particles", "");
	public static final boolean ON = PROP.equals("true");
	private static final boolean LITTLE_ENDIAN = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;
	/** BufferBuilder's element bits (its semantic ids: colour 1, UV0 2, UV2 4) that a particle vertex's setUv, setColor and setLight clear. */
	public static final int FILLED = 1 << 1 | 1 << 2 | 1 << 4;
	/** DefaultVertexFormat.PARTICLE's layout (Position, UV0, Color, UV2), read from the format; USABLE false if it isn't the expected one. */
	private static final int UV, COLOR, LIGHT, SIZE;
	private static final boolean USABLE;

	static {
		VertexFormat f = DefaultVertexFormat.PARTICLE;
		UV = f.getElement("UV0").offset();
		COLOR = f.getElement("Color").offset();
		LIGHT = f.getElement("UV2").offset();
		SIZE = f.getVertexSize();
		USABLE = f.getElement("Position").offset() == 0 && SIZE == 28 && UV == 12 && COLOR == 20 && LIGHT == 24;
		if (ON && (mcopt.metal.Log.ON || !USABLE)) System.out.println("mcopt-cpu particles: " + (USABLE ? "on" : "off (unexpected PARTICLE vertex format)"));
	}

	/** Whether the fast path may run at all (the format is laid out as written here). */
	public static boolean usable() {
		return USABLE;
	}

	/** Implemented by BufferBuilder (ParticleBufferBuilderMixin). */
	public interface Sink {
		/** renderRotatedQuad's quad written straight into this builder: its first vertex's address, or -1 (vanilla's path must run). */
		long mcopt$particle(float x, float y, float z, float xRot, float yRot, float zRot, float wRot, float scale, float u0, float u1, float v0,
			float v1, int color, int lightCoords);
	}

	/** Per-builder scratch (a builder is used by one thread at a time). */
	public static final class Scratch {
		final Vector3f pos = new Vector3f();
		final Quaternionf rotation = new Quaternionf();
	}

	private FastParticles() {
	}

	/** QuadParticleRenderState.renderRotatedQuad's four vertices at p, in its order. */
	public static void quad(long p, float x, float y, float z, float xRot, float yRot, float zRot, float wRot, float scale, float u0, float u1,
		float v0, float v1, int color, int lightCoords, Scratch s) {
		Quaternionf rotation = s.rotation.set(xRot, yRot, zRot, wRot);
		vertex(p, rotation, x, y, z, 1.0F, -1.0F, scale, u1, v1, color, lightCoords, s.pos);
		vertex(p + SIZE, rotation, x, y, z, 1.0F, 1.0F, scale, u1, v0, color, lightCoords, s.pos);
		vertex(p + 2L * SIZE, rotation, x, y, z, -1.0F, 1.0F, scale, u0, v0, color, lightCoords, s.pos);
		vertex(p + 3L * SIZE, rotation, x, y, z, -1.0F, -1.0F, scale, u0, v1, color, lightCoords, s.pos);
	}

	/** QuadParticleRenderState.renderVertex: the same vector arithmetic, then the bytes of BufferBuilder's addVertex, setUv, setColor, setLight. */
	private static void vertex(long p, Quaternionf rotation, float x, float y, float z, float nx, float ny, float scale, float u, float v, int color,
		int lightCoords, Vector3f scratch) {
		scratch.set(nx, ny, 0.0F).rotate(rotation).mul(scale).add(x, y, z);
		RawMem.putFloat(p, scratch.x());
		RawMem.putFloat(p + 4L, scratch.y());
		RawMem.putFloat(p + 8L, scratch.z());
		RawMem.putFloat(p + UV, u);
		RawMem.putFloat(p + UV + 4L, v);
		// (BufferBuilder.putRgba, putPackedUv)
		int abgr = ARGB.toABGR(color);
		RawMem.putInt(p + COLOR, LITTLE_ENDIAN ? abgr : Integer.reverseBytes(abgr));
		if (LITTLE_ENDIAN) {
			RawMem.putInt(p + LIGHT, lightCoords);
		} else {
			RawMem.putShort(p + LIGHT, (short) (lightCoords & 65535));
			RawMem.putShort(p + LIGHT + 2L, (short) (lightCoords >> 16 & 65535));
		}
	}

}
