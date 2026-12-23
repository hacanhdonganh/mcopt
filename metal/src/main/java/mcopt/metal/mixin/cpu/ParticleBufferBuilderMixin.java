package mcopt.metal.mixin.cpu;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import mcopt.metal.cpu.FastParticles;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/** -Dmcopt.cpu.particles=true|verify: a PARTICLE BufferBuilder takes a particle's whole quad at once (FastParticles). */
@Mixin(BufferBuilder.class)
abstract class ParticleBufferBuilderMixin implements FastParticles.Sink {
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
	private FastParticles.Scratch mcopt$scratch;

	@Override
	public long mcopt$particle(float x, float y, float z, float xRot, float yRot, float zRot, float wRot, float scale, float u0, float u1, float v0,
		float v1, int color, int lightCoords) {
		// (not building: vanilla throws; lines: vanilla duplicates each vertex; within 4 of the limit: vanilla throws at the vertex past it)
		if (this.format != DefaultVertexFormat.PARTICLE || !FastParticles.usable() || !this.building || this.primitiveTopology == PrimitiveTopology.LINES
			|| this.vertices > 16777215 - 4) return -1L;
		// four of vanilla's beginVertex: the previous vertex checked (only the first can fail: each vertex here leaves no element
		// missing), the count, one reservation of the four vertices' bytes, the pointer at the last of them; then the missing-element
		// mask as the last vertex's addVertex, setUv, setColor and setLight leave it
		this.endLastVertex();
		this.vertices += 4;
		long p = this.buffer.reserve(4 * this.vertexSize);
		this.vertexPointer = p + 3L * this.vertexSize;
		this.elementsToFill = this.initialElementsToFill & ~FastParticles.FILLED;
		FastParticles.Scratch s = this.mcopt$scratch;
		if (s == null) this.mcopt$scratch = s = new FastParticles.Scratch();
		FastParticles.quad(p, x, y, z, xRot, yRot, zRot, wRot, scale, u0, u1, v0, v1, color, lightCoords, s);
		return p;
	}
}
