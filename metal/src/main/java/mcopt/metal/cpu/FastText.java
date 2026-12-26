package mcopt.metal.cpu;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.nio.ByteOrder;
import net.minecraft.util.ARGB;
import org.joml.Matrix4fc;
import org.joml.Vector3f;

/**
 * -Dmcopt.cpu.text=true: Sodium's glyph path. A glyph's quad (BakedSheetGlyph.render: every character of the GUI, F3, chat, signs and
 * name tags) written straight into its POSITION_COLOR_TEX_LIGHTMAP BufferBuilder: vanilla's four addVertex(Matrix4fc, ...)
 * .setColor.setUv.setLight chains, each with a new Vector3f for the transformed position and each call finding its element in the
 * format, become one reservation of the four vertices and direct writes.
 *
 * <p>Bit-identical: the corner coordinates are vanilla's sums in vanilla's order, positions come from the same Matrix4fc.transformPosition
 * (into a reused vector), and each byte is written with BufferBuilder's encoding at its offset; the builder's vertex count, last-vertex
 * pointer and missing-element mask end as vanilla's calls leave them. Another format, a line topology, a builder not building or near
 * its vertex limit take vanilla's path.
 *
 * @relies net.minecraft.client.gui.font.glyphs.BakedSheetGlyph.render: the same corners in the same order
 * @relies net.minecraft.client.gui.font.glyphs.BakedSheetGlyph.renderChar: the same corners in the same order
 * @relies net.minecraft.client.gui.font.glyphs.BakedSheetGlyph.buildEffect: the same corners in the same order
 */
public final class FastText {
	public static final boolean ON = Boolean.getBoolean("mcopt.cpu.text");
	private static final boolean LITTLE_ENDIAN = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;
	/** The elements a glyph vertex's setColor, setUv and setLight fill (BufferBuilder's semantic ids: colour 1, UV0 2, UV2 4). */
	public static final int FILLED = 1 << 1 | 1 << 2 | 1 << 4;
	private static final int COLOR, UV, LIGHT, SIZE;
	private static final boolean USABLE;

	static {
		VertexFormat f = DefaultVertexFormat.POSITION_COLOR_TEX_LIGHTMAP;
		COLOR = f.getElement("Color").offset();
		UV = f.getElement("UV0").offset();
		LIGHT = f.getElement("UV2").offset();
		SIZE = f.getVertexSize();
		USABLE = f.getElement("Position").offset() == 0 && SIZE == 28 && COLOR == 12 && UV == 16 && LIGHT == 24;
		if (ON && (mcopt.metal.Log.ON || !USABLE)) System.out.println("mcopt-cpu text: " + (USABLE ? "on" : "off (unexpected POSITION_COLOR_TEX_LIGHTMAP layout)"));
	}

	private FastText() {
	}

	public static boolean usable() {
		return USABLE;
	}

	/** Implemented by BufferBuilder (TextBufferBuilderMixin). */
	public interface Sink {
		/**
		 * Four vertices (x[i], y[i], z) transformed by pose, colour, the given UVs and light, in order: true if written, false if vanilla's
		 * path must run.
		 */
		boolean mcopt$quad(Matrix4fc pose, float x0, float y0, float x1, float y1, float x2, float y2, float x3, float y3, float z, int color,
			float u0, float v0, float u1, float v1, float u2, float v2, float u3, float v3, int light);
	}

	/** Per-builder scratch (a builder is used by one thread at a time). */
	public static final class Scratch {
		final Vector3f pos = new Vector3f();
	}

	/** One vertex at p: VertexConsumer.addVertex(Matrix4fc, x, y, z) then BufferBuilder's setColor, setUv, setLight bytes. */
	public static void vertex(long p, Matrix4fc pose, float x, float y, float z, int color, float u, float v, int light, Scratch s) {
		Vector3f pos = pose.transformPosition(x, y, z, s.pos);
		RawMem.putFloat(p, pos.x());
		RawMem.putFloat(p + 4L, pos.y());
		RawMem.putFloat(p + 8L, pos.z());
		int abgr = ARGB.toABGR(color);
		RawMem.putInt(p + COLOR, LITTLE_ENDIAN ? abgr : Integer.reverseBytes(abgr));
		RawMem.putFloat(p + UV, u);
		RawMem.putFloat(p + UV + 4L, v);
		if (LITTLE_ENDIAN) {
			RawMem.putInt(p + LIGHT, light);
		} else {
			RawMem.putShort(p + LIGHT, (short) (light & 65535));
			RawMem.putShort(p + LIGHT + 2L, (short) (light >> 16 & 65535));
		}
	}

	public static int size() {
		return SIZE;
	}
}
