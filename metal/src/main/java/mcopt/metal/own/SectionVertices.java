package mcopt.metal.own;

import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.util.ARGB;
import org.lwjgl.system.MemoryUtil;

/** Expand vanilla 26.4 section faces for the Metal arena when the custom compiler isn't used (e.g. OIT). */
public final class SectionVertices {
	private SectionVertices() {
	}

	public static ByteBuffer expand(ByteBuffer packed, ChunkSectionLayer layer, int count) {
		int stride = layer.vertexBufferFaceSize(), bakedStride = layer.vertexBufferBakedFaceSize();
		int table = Math.multiplyExact(count, stride);
		ByteBuffer src = packed.slice().order(ByteOrder.nativeOrder());
		if (stride < 24 || bakedStride < 80 || table > src.limit()) throw new IllegalArgumentException("Invalid section layout");
		ByteBuffer result = MemoryUtil.memAlloc(Math.multiplyExact(count, 4 * 28));
		try {
			for (int face = 0; face < table; face += stride) {
				int offset = src.getInt(face);
				float x = SectionBufferBuilder.unpackPositionChannel(offset);
				float y = SectionBufferBuilder.unpackPositionChannel(offset >>> 8);
				float z = SectionBufferBuilder.unpackPositionChannel(offset >>> 16);
				int tint = (src.getInt(face + 4) >>> 8) | 0xff000000;
				int baked = Math.addExact(table, Math.multiplyExact(src.getInt(face + 20), bakedStride));
				for (int v = 0; v < 4; v++) {
					int vertex = baked + v * (bakedStride / 4);
					int light = Short.toUnsignedInt(src.getShort(face + 12 + 2 * v));
					result.putFloat(x + src.getFloat(vertex)).putFloat(y + src.getFloat(vertex + 4)).putFloat(z + src.getFloat(vertex + 8));
					result.putInt(ARGB.scaleRGB(tint, Byte.toUnsignedInt(src.get(face + 8 + v))));
					result.putLong(src.getLong(vertex + 12));
					result.putInt((light & 255) | ((light & 0xff00) << 8));
				}
			}
			return result.flip();
		} catch (Throwable t) {
			MemoryUtil.memFree(result);
			throw t;
		}
	}
}
