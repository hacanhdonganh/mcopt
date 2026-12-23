package mcopt.metal.mixin.cpu;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import mcopt.metal.cpu.FastText;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/** -Dmcopt.cpu.text: a POSITION_COLOR_TEX_LIGHTMAP BufferBuilder takes a glyph's whole quad at once (FastText). */
@Mixin(BufferBuilder.class)
abstract class TextBufferBuilderMixin implements FastText.Sink {
	@Shadow @Final private ByteBufferBuilder buffer;
	@Shadow private long vertexPointer;
	@Shadow private int vertices;
	@Shadow @Final private VertexFormat format;
	@Shadow @Final private PrimitiveTopology primitiveTopology;
	@Shadow @Final private int vertexSize;
	@Shadow @Final private int initialElementsToFill;
	@Shadow private int elementsToFill;
	@Shadow private boolean building;

	@Shadow
	private void endLastVertex() {
	}

	@Unique
	private FastText.Scratch mcopt$textScratch;

	@Override
	public boolean mcopt$quad(Matrix4fc pose, float x0, float y0, float x1, float y1, float x2, float y2, float x3, float y3, float z, int color,
		float u0, float v0, float u1, float v1, float u2, float v2, float u3, float v3, int light) {
		// (as ParticleBufferBuilderMixin: not building, lines or near the limit go vanilla's way, which throws or duplicates as before)
		if (this.format != DefaultVertexFormat.POSITION_COLOR_TEX_LIGHTMAP || !FastText.usable() || !this.building
			|| this.primitiveTopology == PrimitiveTopology.LINES || this.vertices > 16777215 - 4) return false;
		this.endLastVertex();
		this.vertices += 4;
		long p = this.buffer.reserve(4 * this.vertexSize);
		this.vertexPointer = p + 3L * this.vertexSize;
		this.elementsToFill = this.initialElementsToFill & ~FastText.FILLED;
		FastText.Scratch s = this.mcopt$textScratch;
		if (s == null) this.mcopt$textScratch = s = new FastText.Scratch();
		int size = FastText.size();
		FastText.vertex(p, pose, x0, y0, z, color, u0, v0, light, s);
		FastText.vertex(p + size, pose, x1, y1, z, color, u1, v1, light, s);
		FastText.vertex(p + 2L * size, pose, x2, y2, z, color, u2, v2, light, s);
		FastText.vertex(p + 3L * size, pose, x3, y3, z, color, u3, v3, light, s);
		return true;
	}
}
